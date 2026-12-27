package com.silverbp.android.ui.coach

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.coach.voice.VoicePhase
import com.silverbp.android.coach.voice.VoiceSessionController
import com.silverbp.android.coach.voice.VoiceState
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.ui.settings.ProviderMark
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay

private val ice = Color(0xffa9dcff)
private val ember = Color(0xffffc278)
private val mist = Color(0xffcbd8ee)
private val glassRim = Brush.horizontalGradient(listOf(ice, Color(0xffb6a8ff), ember))
private val pill = CircleShape

@Composable
internal fun LiveVoice(
    state: VoiceState,
    session: VoiceSessionController,
    close: () -> Unit,
    reducedMotion: Boolean,
) {
    var edit by remember { mutableStateOf(false) }
    val idle = state.idleRemaining
    LaunchedEffect(idle != null) { if (idle != null) edit = false }
    if (edit && idle == null) {
        ModalBottomSheet(
            onDismissRequest = { edit = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${state.timeLabel}  ·  ${state.costLabel}", fontWeight = FontWeight.Medium)
                VoiceOptionsEditor(state.options) { session.changeOptions(it) }
                Text("通話中變更會在下一輪生效。靜音期間仍可能計費。")
                Button(onClick = { edit = false }, modifier = Modifier.fillMaxWidth()) { Text("完成") }
                Button(onClick = session::end, modifier = Modifier.fillMaxWidth()) { Text("結束通話") }
            }
        }
    }

    Column(
        Modifier.widthIn(max = 520.dp).fillMaxSize().drawWithCache {
            val rand = Random(215)
            val stars = List(145) { Offset(rand.nextFloat() * size.width, rand.nextFloat() * size.height) }
            val nebula = Brush.radialGradient(
                listOf(Color(0x52273d87), Color.Transparent), Offset(size.width * .78f, size.height * .28f), size.width * .7f,
            )
            onDrawBehind {
                drawRect(nebula)
                stars.forEachIndexed { i, p -> drawCircle(mist, (if (i % 14 == 0) .8f else .35f).dp.toPx(), p, alpha = .42f) }
            }
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Short windows can scroll the header away while the end button stays fixed.
        BoxWithConstraints(Modifier.weight(1f)) {
            val density = LocalDensity.current
            val scroll = rememberScrollState()
            var headerHeight by remember { mutableStateOf(80.dp) }
            val captionHeight = (maxHeight - headerHeight - maxWidth * (276f / 430) - 46.dp).coerceAtLeast(172.dp)
            val hasText = state.userText.isNotEmpty() || state.coachText.isNotEmpty()
            LaunchedEffect(hasText, scroll.maxValue) {
                if (hasText && !scroll.isScrollInProgress) scroll.scrollTo(scroll.maxValue)
            }
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } }) {
                    VoiceHeader(state, close)
                }
                VoiceSingularity(
                    state.options.mode, { session.changeOptions(state.options.copy(mode = it)) },
                    state.phase == VoicePhase.Speaking, reducedMotion,
                )
                SpeakingStatus(state, reducedMotion)
                Captions(state.userText, state.coachText, Modifier.fillMaxWidth().height(captionHeight))
            }
        }
        if (idle != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("還要繼續通話嗎？\n${idle} 秒後結束", Modifier.weight(1f), color = ember, fontSize = 16.sp)
                Button(onClick = { session.continueCall() }) { Text("繼續通話") }
            }
        } else if (state.elapsedMs >= 600_000 || state.muted || state.optionsNotice != null) {
            Text(
                when {
                    state.elapsedMs >= 600_000 -> "通話已達 10 分鐘 · ${state.costLabel} · 15 分鐘自動結束"
                    state.muted -> "已靜音 · ${state.timeLabel} · ${state.costLabel} · 仍可能計費"
                    else -> state.optionsNotice.orEmpty()
                }, color = ember, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
        }
        CommandPod(state, session, onOptions = { edit = true })
        Text(
            "僅供運動與健康參考，非醫療診斷；若胸痛或頭暈請撥 119",
            Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            textAlign = TextAlign.Center, fontSize = 13.sp, lineHeight = 19.sp, color = Color(0xffb3c0d6),
        )
    }
}

@Composable
private fun VoiceHeader(state: VoiceState, close: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
        val stacked = maxWidth < 348.dp * LocalDensity.current.fontScale
        val meter: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.timeLabel, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text(
                    state.costLabel, Modifier.background(Color(0x2078a0e6), pill)
                        .border(1.dp, Color(0x42bed7ff), pill).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = mist, fontSize = 14.sp,
                )
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                IconButton(
                    onClick = close,
                    modifier = Modifier.size(48.dp).background(Color(0x1a78a0e6), pill).border(1.dp, Color(0x42bed7ff), pill),
                ) { Icon(Icons.Default.Close, "關閉並結束通話", tint = Color.White) }
                ProviderMark(RecognitionBackend.XAI, Color.White, Modifier.size(23.dp))
                Text("Grok Voice", fontWeight = FontWeight.SemiBold, fontSize = 18.sp, color = Color.White)
                val dot = if (state.live) Color(0xff5cf2ac) else ember
                Box(
                    Modifier.size(9.dp).semantics { contentDescription = if (state.live) "通話中" else "連線中" }
                        .drawBehind {
                            drawCircle(dot.copy(.22f), size.width)
                            drawCircle(dot)
                        },
                )
                Spacer(Modifier.weight(1f))
                if (!stacked) meter()
            }
            if (stacked) meter()
            Row(
                Modifier.background(Color(0x99080e20), pill).border(1.dp, Color(0x33aac8ff), pill)
                    .padding(horizontal = 12.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(Icons.Default.Lock, null, Modifier.size(14.dp), tint = ice)
                Text(
                    if (state.attached) "已載入近 7 天摘要 · 唯讀" else "未附加健康摘要 · 唯讀",
                    color = mist, fontSize = 13.sp, lineHeight = 20.sp,
                )
            }
        }
    }
}

@Composable
private fun SpeakingStatus(state: VoiceState, reduced: Boolean) {
    val label = when (state.phase) {
        VoicePhase.Connecting -> "正在連線"
        VoicePhase.Thinking -> "AI 教練正在思考"
        VoicePhase.Speaking -> "AI 教練正在說話"
        else -> if (state.muted) "已靜音" else "AI 教練正在聆聽"
    }
    val phase = produceState(0f, reduced, state.phase, state.muted) {
        if (reduced || state.muted && state.phase == VoicePhase.Listening) return@produceState
        val start = withFrameMillis { it }
        while (true) {
            delay(40)
            value = withFrameMillis { (it - start) / if (state.phase == VoicePhase.Speaking) 225f else 440f }
        }
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            repeat(2) { side ->
                val color = if (side == 0) ice else ember
                repeat(4) { n ->
                    val path = Path()
                    for (i in 0..64) {
                        val t = i / 64f
                        val x = size.width * t * .31f
                        val wave = sin(14 * t + n * .95f - phase.value + sin(5 * t + n))
                        val y = center.y + wave * sin(PI * t).toFloat() * (14 - n * 2).dp.toPx()
                        if (i == 0) path.moveTo(if (side == 0) 0f else size.width, y)
                        else path.lineTo(if (side == 0) x else size.width - x, y)
                    }
                    drawPath(path, color, alpha = 1f - n * .24f, style = Stroke(if (n == 0) 1.5.dp.toPx() else .8.dp.toPx()))
                }
            }
            drawLine(glassRim, Offset(size.width * .12f, size.height - 1), Offset(size.width * .88f, size.height - 1), alpha = .38f)
        }
        Text(
            label, Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                .background(Color(0xec02030a), pill).padding(horizontal = 6.dp),
            color = Color.White, fontSize = 19.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}

private val keyNumber = Regex("""\d+(?:[./／]\d+)?(?:\s*(?:%|％|組|下|次|分鐘|小時|天|公斤|毫米汞柱))?""")

@Composable
private fun Captions(user: String, coach: String, modifier: Modifier) {
    val scroll = rememberScrollState()
    val shape = RoundedCornerShape(24.dp)
    // Follow the live turn unless the user has scrolled back to read an earlier line.
    var lastBottom by remember { mutableIntStateOf(0) }
    LaunchedEffect(scroll.maxValue) {
        if (!scroll.isScrollInProgress && scroll.value >= lastBottom) scroll.scrollTo(scroll.maxValue)
        lastBottom = scroll.maxValue
    }
    Column(
        modifier.padding(horizontal = 14.dp, vertical = 4.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(Color(0xf20c1534), Color(0xf2070c20), Color(0xf8050817))))
            .drawWithCache {
                val left = Brush.radialGradient(listOf(Color(0x3859aaff), Color.Transparent), Offset(46.dp.toPx(), 0f), size.width * .55f)
                val right = Brush.radialGradient(listOf(Color(0x29ff9d52), Color.Transparent), Offset(size.width, 0f), size.width * .5f)
                val origin = Offset(size.width * .5f, -size.width * .45f)
                onDrawBehind {
                    drawRect(left)
                    drawRect(right)
                    for (r in listOf(.53f, .67f, .83f, 1f, 1.2f)) {
                        drawCircle(glassRim, r * size.width, origin, alpha = .095f, style = Stroke(.7.dp.toPx()))
                    }
                    for (i in -7..7) drawLine(glassRim, origin, Offset(center.x + size.width * i * .21f, size.height), alpha = .08f)
                    repeat(41) { i ->
                        val y = size.height * (.14f + i * .018f)
                        val length = if (i % 10 == 0) 9.dp else 4.dp
                        drawLine(ember, Offset(size.width - length.toPx(), y), Offset(size.width - 3.dp.toPx(), y), alpha = .54f)
                    }
                }
            }.border(1.dp, glassRim, shape).verticalScroll(scroll).padding(top = 14.dp, bottom = 56.dp),
    ) {
        Caption(coach = false, text = user.ifEmpty { "…" })
        Caption(coach = true, text = coach.ifEmpty { "…" })
    }
}

@Composable
private fun Caption(coach: Boolean, text: String) {
    val tint = if (coach) ember else ice
    val styled = remember(text, coach) {
        buildAnnotatedString {
            append(text)
            if (coach) keyNumber.findAll(text).forEach { match ->
                addStyle(SpanStyle(Color(0xffffcf8c), fontWeight = FontWeight.Bold), match.range.first, match.range.last + 1)
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().drawBehind {
            val p = Offset(20.dp.toPx(), 11.sp.toPx())
            val rail = Brush.verticalGradient(if (coach) listOf(ember, Color.Transparent) else listOf(ice, Color(0xffa99cf0)))
            drawLine(rail, p, Offset(p.x, size.height), 1.2.dp.toPx(), alpha = .6f)
            if (coach) {
                drawLine(ember, p.copy(y = 0f), p, alpha = .5f)
                drawCircle(Brush.radialGradient(listOf(ember.copy(.7f), Color.Transparent), p, 15.dp.toPx()), 15.dp.toPx(), p)
            }
            val radius = if (coach) 7.dp.toPx() else 4.6.dp.toPx()
            drawCircle(Color(0xff080c1e), radius, p)
            drawCircle(tint, radius, p, style = Stroke(1.5.dp.toPx()))
            if (coach) drawCircle(Color(0xfffff0d8), 3.8.dp.toPx(), p)
        }.padding(start = 38.dp, end = 17.dp, bottom = if (coach) 0.dp else 19.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (coach) "AI 教練" else "你", color = tint, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp)
            if (coach) Spacer(Modifier.padding(start = 12.dp).weight(1f).height(1.dp).background(ember.copy(.22f)))
        }
        Text(
            styled, color = if (coach) Color.White else Color(0xffd9e5f8),
            fontWeight = if (coach) FontWeight.Medium else FontWeight.Normal,
            fontSize = if (coach) 23.sp else 19.sp, lineHeight = if (coach) 36.sp else 29.sp,
        )
    }
}

@Composable
private fun CommandPod(state: VoiceState, session: VoiceSessionController, onOptions: () -> Unit) {
    val panel = RoundedCornerShape(26.dp)
    val button = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            .background(Brush.verticalGradient(listOf(Color(0xff1b2750), Color(0xff090e21))), panel)
            .border(1.dp, glassRim, panel).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val label = String.format(Locale.US, "%s · %.1fx", state.options.mode.name, state.options.speed)
        Command(label, Icons.Default.GraphicEq, Modifier.weight(1.25f), state.live, onOptions, voice = true)
        Command(
            if (state.muted) "取消靜音" else "靜音", if (state.muted) Icons.Default.MicOff else Icons.Default.Mic,
            Modifier.weight(.88f), state.live, { session.toggleMute() },
        )
        Command(
            "插話", Icons.Default.BackHand,
            Modifier.weight(.94f).background(Brush.verticalGradient(listOf(Color(0xff395c90), Color(0xff1e2f5a))), button)
                .border(1.dp, ice.copy(.62f), button),
            state.phase == VoicePhase.Thinking || state.phase == VoicePhase.Speaking, { session.interrupt() },
        )
        Command(
            "結束通話", Icons.Default.CallEnd,
            Modifier.weight(1.12f).drawBehind {
                drawCircle(Color(0x22ff2f4c), size.minDimension * .64f)
            }.background(Brush.verticalGradient(listOf(Color(0xfff8485a), Color(0xffc3122f))), button)
                .border(1.dp, Color(0x66ffc3c6), button),
            true, session::end,
        )
    }
}

@Composable
private fun Command(
    label: String,
    icon: ImageVector,
    modifier: Modifier,
    enabled: Boolean,
    click: () -> Unit,
    voice: Boolean = false,
) {
    Column(
        modifier.heightIn(min = 74.dp).clip(RoundedCornerShape(18.dp))
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = if (voice) "聲線與語速" else label, onClick = click)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(26.dp), tint = if (voice) ember else if (enabled) Color.White else mist)
            if (voice) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(17.dp), tint = mist)
        }
        Text(label, color = Color.White, textAlign = TextAlign.Center, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}
