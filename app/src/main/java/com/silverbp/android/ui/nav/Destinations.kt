package com.silverbp.android.ui.nav

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.ui.graphics.vector.ImageVector
import com.silverbp.android.R
import com.silverbp.android.core.search.ReadingType
import java.net.URLEncoder
import java.time.LocalDate

sealed class TabDestination(val route: String, val labelRes: Int, val icon: ImageVector) {
    data object Today    : TabDestination("today",    R.string.tab_today,    Icons.Filled.Home)
    // Data hub hosts the BP history list (紀錄) + analytics (分析), mirroring iOS DataHubView.
    data object Data     : TabDestination("data",     R.string.tab_data,     Icons.Filled.Assessment)
    data object Exercise : TabDestination("exercise", R.string.tab_exercise, Icons.AutoMirrored.Filled.DirectionsRun)
    data object Nutrition: TabDestination("nutrition", R.string.tab_nutrition, Icons.Filled.Restaurant)
    data object Coach    : TabDestination("coach",    R.string.tab_coach,    Icons.Filled.Favorite)

    companion object {
        // Lazy because Kotlin initialises the companion object before the
        // sealed class's data-object children, so eager listOf(...) here
        // would capture nulls and crash NavigationBar at first render.
        val all: List<TabDestination> by lazy {
            listOf(Today, Data, Exercise, Nutrition, Coach)
        }
    }
}

object Routes {
    const val HOME = "home"

    const val ARG_CALENDAR_TYPE = "type"
    const val ARG_CALENDAR_WEEK = "week"
    const val ARG_CALENDAR_DAY = "day"
    const val MEASUREMENT_CALENDAR = "calendar/{type}?week={week}&day={day}"
    fun measurementCalendar(type: ReadingType, thisWeek: Boolean = false) =
        "calendar/${type.name}?week=$thisWeek"
    fun measurementDay(type: ReadingType, date: LocalDate) = "calendar/${type.name}?day=$date"

    const val CAPTURE = "capture"
    const val CONFIRM = "confirm"           // confirm/{readingId?}
    const val CONFIRM_NEW = "confirm/new"   // brand-new manual entry
    fun confirmEdit(id: String) = "confirm/$id"
    const val ARG_READING_ID = "readingId"

    const val ARG_BP_SESSION_MEMBER = "bpSessionMember"
    const val BP_SESSION = "bp/session/{bpSessionMember}"
    const val BP_SESSION_CAPTURE = "bp/session/capture/camera"
    const val BP_SESSION_CONFIRM = "bp/session/confirm/{readingId}"
    fun bpSession(memberId: String) = "bp/session/$memberId"
    fun bpSessionConfirm(draft: Boolean) = "bp/session/confirm/" + if (draft) "draft" else "new"

    // Blood-glucose (血糖, v19) capture → confirm flow. Root-level so the bottom
    // bar hides while active, mirroring the BP CAPTURE/CONFIRM routes. CONFIRM
    // reads the staged OCR/camera draft from GlucoseCaptureSessionHolder when the
    // arg is "draft"; "new" is manual entry; the {glucoseId} pattern edits an
    // existing row.
    const val GLUCOSE_CAPTURE = "glucose/capture"
    const val GLUCOSE_CONFIRM = "glucose/confirm"           // glucose/confirm/{glucoseId}
    const val GLUCOSE_CONFIRM_NEW = "glucose/confirm/new"   // manual entry
    const val GLUCOSE_CONFIRM_DRAFT = "glucose/confirm/draft" // consume staged camera draft
    fun glucoseConfirmEdit(id: String) = "glucose/confirm/$id"
    const val ARG_GLUCOSE_ID = "glucoseId"

    // Weight management (體重) capture → confirm flow. Root-level so the bottom
    // bar hides while active, mirroring the glucose CAPTURE/CONFIRM routes.
    // CAPTURE is the scale-photo camera screen; CONFIRM reads the staged
    // OCR/camera draft from WeightCaptureSessionHolder when the arg is "draft";
    // CONFIRM_NEW is manual entry; the {weightId} pattern edits an existing row.
    const val WEIGHT_CAPTURE = "weight/capture"
    const val WEIGHT_CONFIRM = "weight/confirm"             // weight/confirm/{weightId}
    const val WEIGHT_CONFIRM_NEW = "weight/confirm/new"     // manual entry
    const val WEIGHT_CONFIRM_DRAFT = "weight/confirm/draft" // consume staged draft
    fun weightConfirmEdit(id: String) = "weight/confirm/$id"
    const val ARG_WEIGHT_ID = "weightId"

    const val ARG_BACKFILL_DATE = "backfillDate"
    const val ARG_BACKFILL_MEMBER = "backfillMember"

    fun confirmationPattern(base: String, idArg: String) =
        "$base/{$idArg}?$ARG_BACKFILL_DATE={$ARG_BACKFILL_DATE}&$ARG_BACKFILL_MEMBER={$ARG_BACKFILL_MEMBER}"

    /** Carry the member shown in the sheet, even if the global selection changes in transit. */
    fun measurementBackfill(type: ReadingType, date: LocalDate, memberId: String): String {
        require(memberId.isNotBlank())
        val route = when (type) {
            ReadingType.Bp -> CONFIRM_NEW
            ReadingType.Glucose -> GLUCOSE_CONFIRM_NEW
            ReadingType.Weight -> WEIGHT_CONFIRM_NEW
        }
        return "$route?$ARG_BACKFILL_DATE=$date&$ARG_BACKFILL_MEMBER=$memberId"
    }

    const val TRAINING_ANALYSIS = "training/analysis"
    const val TRAINING_SCHEDULE = "training/schedule"
    const val TRAINING_REVIEW = "training/review"
    const val EXERCISE_SESSION = "exercise/session"
    const val EXERCISE_SUMMARY = "exercise/summary"
    const val WORKOUT_BP_INSIGHTS = "exercise/bp/insights"
    const val WORKOUT_BP_CAPTURE = "exercise/bp/capture"
    const val WORKOUT_BP_CONFIRM = "exercise/bp/confirm/{readingId}"
    fun workoutBpConfirm(draft: Boolean) = "exercise/bp/confirm/" + if (draft) "draft" else "new"
    fun exerciseDetail(id: String) = "exercise/detail/$id"

    // Gym-machine console OCR: capture → confirm. Root-level so the bottom bar
    // hides while active, like EXERCISE_SESSION. CONFIRM reads the staged
    // readout from MachineWorkoutDraftHolder.
    const val MACHINE_CAPTURE = "exercise/machine/capture"
    const val MACHINE_CONFIRM_NEW = "exercise/machine/confirm/new"

    // Strength workout flow — root-level so the bottom bar hides while active,
    // mirroring EXERCISE_SESSION/EXERCISE_SUMMARY. The library + exercise detail
    // live inside the Exercise hub tab, so they need no root routes.
    const val STRENGTH_TEMPLATES = "strength/templates"
    const val ARG_TEMPLATE_ID = "templateId"
    const val STRENGTH_TEMPLATE_EDITOR = "strength/template?templateId={templateId}"
    fun strengthTemplateEditor(id: String?) =
        if (id == null) "strength/template" else "strength/template?templateId=${android.net.Uri.encode(id)}"

    const val STRENGTH_SESSION = "strength/session"
    const val STRENGTH_SUMMARY = "strength/summary"
    const val EXERCISE_DETAIL_PATTERN = "exercise/detail/{exerciseId}"
    const val EXERCISE_HISTORY = "exercise/history"
    const val ARG_EXERCISE_ID = "exerciseId"

    const val MEDALS = "achievements/medals"

    // Non-tab modal routes hosted by the root NavHost. Settings is opened
    // from TodayScreen's gear icon; Report is opened from InsightsScreen's
    // bottom button. Both hide the bottom NavigationBar while active.
    const val SETTINGS = "settings"
    const val SETTINGS_ADVANCED = "settings/advanced"
    const val REPORT = "report"
    const val VISIT_SUMMARY = "visit-summary"
    const val PREMIUM = "premium"

    // AI assistant chat — opened from the floating pill on HomeWithTabs (not a tab).
    const val CHAT = "chat"

    // Coach sub-routes hosted by the root NavHost (hide bottom bar while active).
    // Entry points are inside the Coach tab; later iterations may also link from
    // notifications via deep links.
    const val COACH_VOICE = "coach/voice"
    const val SETTINGS_XAI = "settings/advanced/xai"
    const val COACH_WEEKLY_REPORT = "coach/weekly-report"
    const val COACH_WEEKLY_PLAN = "coach/weekly-plan"
    const val COACH_LOG_DIET = "coach/log-diet"
    const val COACH_LOG_SLEEP = "coach/log-sleep"
    const val COACH_LOG_MEDICATION = "coach/log-medication"

    // Medication management — opened from CoachLogMedicationScreen.
    const val COACH_MANAGE_MEDICATIONS = "coach/manage-medications"
    const val COACH_EDIT_MEDICATION_NEW = "coach/edit-medication/new"
    const val COACH_EDIT_MEDICATION_PATTERN = "coach/edit-medication/{medicationId}"
    const val MEDICATION_TIMELINE = "coach/medication-history/{medicationId}"
    const val ARG_MEDICATION_ID = "medicationId"
    fun medicationTimeline(id: String) = "coach/medication-history/$id"
    fun coachEditMedication(id: String) = "coach/edit-medication/$id"

    // Nutrition (飲食) capture → confirm flow. Confirm is root-level so the
    // bottom bar hides while active, like the BP CONFIRM routes. NEW reads the
    // staged draft from NutritionDraftHolder; the {foodLogId} pattern edits an
    // existing row.
    const val NUTRITION_CONFIRM_NEW = "nutrition/confirm/new"
    const val NUTRITION_CONFIRM_PATTERN = "nutrition/confirm/{foodLogId}"
    const val ARG_FOOD_LOG_ID = "foodLogId"
    fun nutritionConfirmEdit(id: String) = "nutrition/confirm/$id"
    const val NUTRITION_BARCODE = "nutrition/barcode"

    // Family care management opens either the overview or one incoming grant.
    const val FAMILY_CARE = "family/care"
    const val ARG_CARE_GRANT_ID = "grantId"
    private const val DASHBOARD_PATH = "$FAMILY_CARE/dashboard"
    const val CARE_DASHBOARD = "$DASHBOARD_PATH?$ARG_CARE_GRANT_ID={$ARG_CARE_GRANT_ID}"

    fun careDashboard(grantId: String? = null): String {
        if (grantId == null) return DASHBOARD_PATH
        // Peer-supplied ids may include query delimiters or the reserved NavType literal "null".
        val encoded = URLEncoder.encode(grantId, "UTF-8").replace("+", "%20")
        return "$DASHBOARD_PATH?$ARG_CARE_GRANT_ID=id-$encoded"
    }

    fun careDashboardGrantId(argument: String?): String? = argument?.removePrefix("id-")

    const val MEMBER_MANAGE = "member/manage"

    // Cross-device sync pairing — opened from SettingsScreen's "跨裝置同步" row.
    const val SYNC_PAIRING = "sync/pairing"

    // Backup / restore — encrypted .sbpbk snapshot export/import flow.
    // Opened from SettingsScreen's "資料備份" row.
    const val BACKUP = "backup"
    const val RESTORE_PREVIEW = "backup/preview"
    const val RESTORE_RESULT = "backup/result"
    const val CSV_IMPORT = "exchange/import"
    const val CSV_EXPORT = "exchange/export"

    // First-launch nickname capture. Routed from AppNavHost when
    // UserSettings.didOnboard is false; clears itself from the back stack on
    // completion so users cannot navigate back into it.
    const val ONBOARDING = "onboarding"

    // First-launch Google sign-in gate (Phase 5). Routed from AppNavHost after
    // onboarding is complete but while UserSettings.googleAccountEmail is blank.
    // Hard gate — clears itself from the back stack once the account is linked.
    const val ONBOARDING_LINK = "onboarding/link"

    // First-launch AI backend picker. Routed from AppNavHost after onboarding is
    // complete but before the Google sign-in gate, while UserSettings.pickedAiBackend
    // is false. Clears itself from the back stack on completion.
    const val ONBOARDING_MODEL = "onboarding/model"
}
