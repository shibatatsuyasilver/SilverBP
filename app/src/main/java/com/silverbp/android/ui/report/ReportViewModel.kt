package com.silverbp.android.ui.report

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.silverbp.android.R
import com.silverbp.android.billing.EntitlementManager
import com.silverbp.android.coach.MedicationHistoryRepository
import com.silverbp.android.core.BpReading
import com.silverbp.android.core.BpRepository
import com.silverbp.android.core.GlucoseReading
import com.silverbp.android.core.GlucoseRepository
import com.silverbp.android.core.db.MedicationDoseDao
import com.silverbp.android.core.db.MedicationRevisionDao
import com.silverbp.android.core.member.CurrentMemberStore
import com.silverbp.android.core.member.MemberRepository
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.reporting.MedicationReport
import com.silverbp.android.reporting.PdfReportRenderer
import com.silverbp.android.settings.UserSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

enum class ReportRange(val days: Long?) {
    ThisMonth(null), LastMonth(null), Last30(30), Last90(90), AllTime(null);
}

sealed class ReportReading {
    data class BloodPressure(val reading: BpReading) : ReportReading()
    data class Glucose(val reading: GlucoseReading) : ReportReading()
}

data class ReportUiState(
    val range: ReportRange = ReportRange.Last30,
    val readings: List<ReportReading> = emptyList(),
    val generatedFile: File? = null,
    val isGenerating: Boolean = false,
    val errorMessage: String? = null,
    // Premium tiering (Phase 3): false → the free summary-only PDF was produced
    // and the screen should show the "full report is Premium" upsell note. With
    // PREMIUM_ENFORCED=false isPremium() is always true, so this stays true and
    // the upsell never shows (zero behaviour change vs. today).
    val isPremium: Boolean = true,
    val prescriptionChanges: Int = 0,
    val doseLogs: Int = 0,
) {
    val hasMedicationRecords get() = prescriptionChanges > 0 || doseLogs > 0
    val canGenerate get() = !isGenerating && (readings.isNotEmpty() || hasMedicationRecords)
}

private class ReportContent(
    val memberId: String,
    val range: ReportRange,
    val from: Instant,
    val until: Instant,
    val readings: List<BpReading>,
    val glucoseReadings: List<GlucoseReading>,
    val medicationReport: MedicationReport,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ReportViewModel(
    private val repo: BpRepository = ServiceLocator.bpRepository,
    private val members: MemberRepository = ServiceLocator.memberRepository,
    private val currentMember: CurrentMemberStore = ServiceLocator.currentMemberStore,
    private val entitlements: EntitlementManager = ServiceLocator.entitlementManager,
    private val glucoseRepo: GlucoseRepository = ServiceLocator.glucoseRepository,
    private val settings: UserSettingsRepository = ServiceLocator.userSettings,
    private val medications: MedicationHistoryRepository = ServiceLocator.medicationHistoryRepository,
    private val doses: MedicationDoseDao = ServiceLocator.database.medicationDoseDao(),
    private val revisions: MedicationRevisionDao = ServiceLocator.database.medicationRevisionDao(),
) : ViewModel() {

    private val rangeFlow = MutableStateFlow(ReportRange.Last30)
    private val generatedFlow = MutableStateFlow<Pair<ReportContent, File>?>(null)
    private val generatingFlow = MutableStateFlow(false)
    private val errorFlow = MutableStateFlow<String?>(null)

    // Bind the export to exactly the member and records shown in the preview.
    // Switching members or deleting a prescription invalidates its share action.
    private val content: StateFlow<ReportContent?> = combine(currentMember.flow, rangeFlow) { id, range ->
        id to range
    }.flatMapLatest { (memberId, range) ->
        val (start, stop) = boundsFor(range)
        combine(
            repo.observeAll(memberId),
            glucoseRepo.observeAll(memberId),
            medications.observeHistoryForMember(memberId),
            doses.observeForRange(start.toEpochMilli(), stop.toEpochMilli()),
            revisions.observeForMember(memberId),
        ) { readings, glucose, meds, logs, history ->
            val (from, until) = boundsFor(range)
            ReportContent(
                memberId, range, from, until,
                readings.filter { it.timestamp >= from && it.timestamp < until },
                glucose.filter { it.timestamp >= from && it.timestamp < until },
                MedicationReport.build(memberId, from, until, meds, logs, history),
            )
        }.onStart<ReportContent?> { emit(null) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val state: StateFlow<ReportUiState> = combine(
        content, generatedFlow, generatingFlow, errorFlow, entitlements.entitlement,
    ) { data, generated, generating, error, _ ->
        if (data == null) return@combine ReportUiState(range = rangeFlow.value)
        ReportUiState(
            range = data.range,
            readings = data.readings.map { ReportReading.BloodPressure(it) } +
                data.glucoseReadings.map { ReportReading.Glucose(it) },
            generatedFile = generated?.takeIf { it.first === data }?.second,
            isGenerating = generating,
            errorMessage = error,
            isPremium = entitlements.isPremium(),
            prescriptionChanges = data.medicationReport.changeCount,
            doseLogs = data.medicationReport.doses.size,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ReportUiState())

    fun setRange(r: ReportRange) {
        rangeFlow.value = r
        generatedFlow.value = null
        errorFlow.value = null
    }

    fun generate(onReady: (File) -> Unit) {
        if (generatingFlow.value) return
        viewModelScope.launch {
            generatingFlow.value = true
            errorFlow.value = null
            try {
                val data = content.value ?: return@launch
                val memberId = data.memberId
                if (memberId != currentMember.current() || data.range != rangeFlow.value) return@launch
                // Cover prints whose readings these are — doctors need the name in
                // a multi-member family. But a solo install (chip hidden, never
                // opted into family) must NOT get a redundant "Subject: Me" line on
                // the doctor-facing PDF (roadmap §3-7 "single-user installs are
                // unaffected"). So only resolve a subject when there's more than
                // one active member, mirroring the switcher-chip / attribution-row
                // visibility rule; with a single member pass blank so the renderer's
                // isNotBlank() guard omits the line. The "Me" fallback covers an
                // unnamed non-owner only in the multi-member case (never persisted
                // as a literal — audit M27).
                val multiMember = members.observeActive().first().size > 1
                val name = if (!multiMember) {
                    ""
                } else {
                    members.findById(UUID.fromString(memberId))?.displayName
                        ?.takeIf { it.isNotBlank() }
                        ?: ServiceLocator.context.getString(R.string.member_me)
                }
                // Classify the report's distribution chart by the member's own
                // guideline, falling back to the owner's setting — same resolution
                // as Today/History/Insights (roadmap §3-1) so the PDF agrees with
                // what the user sees in-app.
                val guideline =
                    runCatching { members.findById(UUID.fromString(memberId)) }.getOrNull()?.guideline
                        ?: settings.flow.first().guideline
                val includeDetail = entitlements.isPremium()
                val file = withContext(Dispatchers.IO) {
                    PdfReportRenderer(ServiceLocator.context).render(
                        data.readings,
                        from = data.from,
                        to = data.until,
                        memberName = name,
                        includeDetail = includeDetail,
                        glucoseReadings = data.glucoseReadings,
                        guideline = guideline,
                        medicationReport = data.medicationReport,
                    )
                }
                if (memberId != currentMember.current() || data.range != rangeFlow.value || content.value !== data) {
                    file.delete()
                    return@launch
                }
                generatedFlow.value = data to file
                onReady(file)
            } catch (error: CancellationException) {
                throw error
            } catch (t: Throwable) {
                // Disk full / no write permission / renderer failure: never let
                // the tap silently no-op — surface a plain message.
                android.util.Log.w("ReportViewModel", "PDF generation failed")
                errorFlow.value = ServiceLocator.context.getString(R.string.report_generate_failed)
            } finally {
                generatingFlow.value = false
            }
        }
    }

    private fun boundsFor(range: ReportRange): Pair<Instant, Instant> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val now = Instant.now()
        return when (range) {
            ReportRange.ThisMonth -> {
                val startOfMonth = today.withDayOfMonth(1).atStartOfDay(zone).toInstant()
                startOfMonth to now
            }
            ReportRange.LastMonth -> {
                val firstOfThis = today.withDayOfMonth(1)
                val firstOfLast = firstOfThis.minusMonths(1)
                firstOfLast.atStartOfDay(zone).toInstant() to firstOfThis.atStartOfDay(zone).toInstant()
            }
            ReportRange.Last30 -> Instant.now().minus(30, ChronoUnit.DAYS) to now
            ReportRange.Last90 -> Instant.now().minus(90, ChronoUnit.DAYS) to now
            ReportRange.AllTime -> Instant.EPOCH to now
        }
    }
}
