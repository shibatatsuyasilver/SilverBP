package com.silverbp.android.ui.coach

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.coach.voice.VoiceError
import com.silverbp.android.coach.voice.VoiceOptions
import com.silverbp.android.coach.voice.VoicePhase
import com.silverbp.android.coach.voice.VoiceReview
import com.silverbp.android.coach.voice.VoiceSessionController
import com.silverbp.android.coach.voice.VoiceState
import com.silverbp.android.coach.voice.observeVoiceOwner
import com.silverbp.android.di.ServiceLocator
import com.silverbp.android.recognition.XaiConfig
import com.silverbp.android.settings.VoiceMode
import com.silverbp.android.ui.components.ExpressivePrimaryButton
import com.silverbp.android.ui.components.StandardCard
import com.silverbp.android.ui.member.MemberSwitcherChip
import java.util.Locale
import kotlinx.coroutines.flow.combine
import kotlin.math.roundToInt

private enum class Entry { OtherMember, NoKey, General, Ready }

@Composable
internal fun CoachVoiceEntry(onVoice: () -> Unit, onSettings: () -> Unit, onMembers: () -> Unit) {
    val entry by remember {
        combine(observeVoiceOwner(), ServiceLocator.userSettings.flow) { owner, settings ->
            when {
                !settings.enableCoach -> null
                owner == null -> Entry.OtherMember
                !settings.coachVoiceEligible -> Entry.NoKey
                settings.coachHealthPolicy.enabledCategories.none {
                    it == HealthCategory.Exercise || it == HealthCategory.BloodPressure
                } -> Entry.General
                else -> Entry.Ready
            }
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    val mode = entry ?: return
    StandardCard(title = "Grok Voice · AI 語音教練") {
        if (mode == Entry.OtherMember) {
            Text("語音教練僅供本人使用，請切換至本人。")
            val selected by ServiceLocator.currentMemberStore.storedId.collectAsStateWithLifecycle(initialValue = null)
            MemberSwitcherChip(selected.orEmpty(), onMembers)
        } else {
            Text(when (mode) {
                Entry.NoKey -> "即時語音需要您自己的 xAI API 金鑰"
                Entry.General -> "可進行一般對話，尚未允許附加健康摘要"
                else -> "和 AI 教練聊聊最近的運動與血壓"
            })
            Text("台灣國語 · 每分鐘約 US$0.08", style = MaterialTheme.typography.bodyMedium)
            ExpressivePrimaryButton(
                text = if (mode == Entry.NoKey) "設定 xAI 金鑰" else "開始語音對話",
                onClick = if (mode == Entry.NoKey) onSettings else onVoice,
                icon = Icons.Filled.GraphicEq,
                fillWidth = true,
            )
        }
    }
}

@Composable
internal fun CoachVoiceScreen(
    onClose: () -> Unit,
    onSettings: () -> Unit,
    vm: CoachVoiceViewModel = viewModel(),
) {
    val session = vm.session
    val state by session.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val status = bars?.isAppearanceLightStatusBars
        val navigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = status == true
            bars?.isAppearanceLightNavigationBars = navigation == true
        }
    }
    var submitted by remember { mutableStateOf(false) }
    val close = {
        session.end()
        onClose()
    }
    BackHandler(onBack = close)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        // An Android permission prompt can pause the activity before the call starts.
        if (submitted || session.state.value.let { it.live || it.phase == VoicePhase.Connecting }) session.end()
    }
    LifecycleStartEffect(session) { onStopOrDispose { session.end() } }

    var pending by remember { mutableStateOf<VoiceReview?>(null) }
    var permission by remember { mutableStateOf<Boolean?>(null) }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission = it
    }
    LaunchedEffect(permission) {
        val granted = permission ?: return@LaunchedEffect
        lifecycle.withResumed {
            pending?.let {
                if (it === session.state.value.review) {
                    submitted = true
                    session.consent(it, granted)
                }
            }
            permission = null
            pending = null
        }
    }

    Box(
        Modifier.fillMaxSize().background(Color(0xff02030a)).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        when (state.phase) {
            VoicePhase.Idle, VoicePhase.Ending -> CircularProgressIndicator(color = Color(0xffa9dcff))
            VoicePhase.Reviewing -> ReviewSheet(
                checkNotNull(state.review), session, state.options, close, pending == null,
            ) { review ->
                pending = review
                microphone.launch(Manifest.permission.RECORD_AUDIO)
            }
            VoicePhase.Ended, VoicePhase.Error -> EndScreen(state, close, onSettings) {
                submitted = false
                session.review()
            }
            else -> LiveVoice(state, session, close, !ValueAnimator.areAnimatorsEnabled())
        }
    }
}

@Composable
private fun ReviewSheet(
    review: VoiceReview,
    session: VoiceSessionController,
    options: VoiceOptions,
    close: () -> Unit,
    ready: Boolean,
    onAgree: (VoiceReview) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 22.dp)) {
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("本次語音對話", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("xAI（Grok）· ${XaiConfig.VOICE_MODEL}", style = MaterialTheme.typography.titleMedium)
                Text("本次語音將即時傳送至 xAI，用來辨識您的語音並產生教練回覆。您說出的內容可能包含個人或健康資訊。")
                Text("每分鐘約 US$0.08，由您的 xAI 帳戶支付。靜音期間仍可能計費，通話最長 15 分鐘。", fontWeight = FontWeight.SemiBold)
                Text("SilverBP 不保存錄音及逐字稿。xAI 如何處理或保留資料，依其服務條款及您的帳戶設定而定。已送出的資料無法收回。")
                Text("近 7 天摘要 · 唯讀", style = MaterialTheme.typography.titleLarge)
                if (review.available.isEmpty()) {
                    Text("尚未授權教練使用運動或血壓資料。可直接進行一般對話。")
                } else {
                    Text("僅將您勾選並在下方預覽的摘要一併傳送給 xAI。")
                    review.available.forEach { category ->
                        val checked = category in review.selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                checked, enabled = ready && !review.loading, role = Role.Checkbox,
                            ) { session.select(category) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(if (category == HealthCategory.Exercise) "運動摘要" else "血壓摘要", fontSize = 18.sp)
                        }
                        if (checked) {
                            val text = if (category == HealthCategory.Exercise) review.context.exercise else review.context.bloodPressure
                            Text(if (review.loading) "正在讀取…" else text ?: "沒有可附加的資料", fontWeight = FontWeight.Medium)
                        }
                    }
                    if (review.selected.isEmpty()) Text("本次不附加健康摘要")
                }
                if (review.generalOnly) Text("依本機安全限制，教練僅提供一般健康說明，不提供訓練建議。")
                VoiceOptionsEditor(options) { session.changeOptions(it) }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = close, modifier = Modifier.heightIn(min = 52.dp)) { Text("取消") }
                Button(
                    onClick = { onAgree(review) },
                    enabled = ready && !review.loading,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                ) { Text("同意並開始通話", fontSize = 17.sp) }
            }
        }
    }
}

@Composable
internal fun VoiceOptionsEditor(options: VoiceOptions, change: (VoiceOptions) -> Unit) {
    Text("聲線與語速", style = MaterialTheme.typography.titleLarge)
    VoiceMode.entries.chunked(2).forEach { modes ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            modes.forEach { mode ->
                FilterChip(
                    selected = options.mode == mode, onClick = { change(options.copy(mode = mode)) },
                    label = { Text(mode.label, fontSize = 16.sp) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                )
            }
        }
    }
    var speed by remember(options.speed) { mutableFloatStateOf(options.speed.toFloat()) }
    Text("語速  ${String.format(Locale.US, "%.1fx", speed)}", fontSize = 18.sp)
    Slider(
        value = speed, onValueChange = { speed = it }, valueRange = 0.7f..1.5f, steps = 7,
        onValueChangeFinished = { change(options.copy(speed = (speed * 10).roundToInt() / 10.0)) },
    )
}

@Composable
private fun EndScreen(state: VoiceState, close: () -> Unit, settings: () -> Unit, retry: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.widthIn(max = 500.dp).verticalScroll(rememberScrollState()).padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Grok Voice", color = Color(0xffa9dcff), fontSize = 20.sp)
        Text(state.error?.message ?: state.endReason ?: "通話已結束", color = Color.White, fontSize = 23.sp, lineHeight = 34.sp)
        Text("${state.timeLabel}  ·  ${state.costLabel}", color = Color(0xffffcf8c), fontSize = 22.sp)
        Text("預估費用，實際金額依 xAI 帳單為準", color = Color(0xffcbd8ee), fontSize = 16.sp)
        when (state.error) {
            VoiceError.MissingKey, VoiceError.InvalidKey -> Button(onClick = settings) { Text("設定 xAI 金鑰") }
            VoiceError.Permission -> {
                Button(onClick = {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri()))
                }) { Text("前往系統設定") }
                Button(onClick = retry) { Text("重新檢閱並開始") }
            }
            VoiceError.Emergency, VoiceError.Owner -> Unit
            else -> Button(onClick = retry) { Text("重新檢閱並開始") }
        }
        OutlinedButton(onClick = close) { Text("返回教練", color = Color.White) }
    }
}

internal val VoiceState.timeLabel get() = String.format(Locale.US, "%02d:%02d", elapsedMs / 60_000, elapsedMs / 1000 % 60)
internal val VoiceState.costLabel get() = String.format(Locale.US, "約 US$%.2f", estimatedUsd)
