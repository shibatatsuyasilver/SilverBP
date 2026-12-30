package com.silverbp.android.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.R
import com.silverbp.android.chat.ChatModel
import com.silverbp.android.chat.ChatModelDirectory
import com.silverbp.android.chat.ChatModelOption
import com.silverbp.android.chat.HealthCategory
import com.silverbp.android.recognition.ReasoningEffort
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.recognition.supportsExtraHigh
import com.silverbp.android.ui.settings.ProviderMark
import com.silverbp.android.ui.settings.palette

private val names = mapOf(
    "gemini-4-neon" to "Gemini 4 Neon",
    "gemini-4-carbon" to "Gemini 4 Carbon",
    "gemini-helium" to "Gemini Helium",
    "gemini-3.8-flash" to "Gemini 3.8 Flash",
    "gemini-3.5-flash-lite" to "Gemini 3.5 Flash Lite",
    "gpt-6.3-astra" to "GPT-6.3 Astra",
    "gpt-6.2-sol" to "GPT-6.2 Sol",
    "gpt-6.1-terra" to "GPT-6.1 Terra",
    "gpt-6-luna" to "GPT-6 Luna",
    "grok-4.7" to "Grok 4.7",
    "claude-opus-5-6" to "Claude Opus 5.6",
    "claude-sonnet-5-6" to "Claude Sonnet 5.6",
    "claude-haiku-5-5" to "Claude Haiku 5.5",
    "gemma-4-E2B-it" to "Gemma 4 E2B",
    "gemma-4-E4B-it" to "Gemma 4 E4B",
    "gemma-3n-E4B-it" to "Gemma 3n E4B",
    "gemini-nano" to "Gemini Nano",
)
private val newModels = setOf("gemini-4-neon", "gemini-helium", "gpt-6.3-astra", "grok-4.7", "claude-opus-5-6")
private val ChatModelOption.title get() = if (custom) model.id else names[model.id] ?: model.id

@Composable
private fun ChatModelOption.Mark(modifier: Modifier) {
    if (model.backend == RecognitionBackend.AICore) {
        ProviderMark(RecognitionBackend.Cloud, hudColors().cyan, modifier)
    } else {
        ProviderMark(model.backend, model.backend.palette().mark, modifier)
    }
}

private val ReasoningEffort.label get() = when (this) {
    ReasoningEffort.Low -> R.string.hud_low
    ReasoningEffort.Medium -> R.string.hud_medium
    ReasoningEffort.High -> R.string.hud_high
    ReasoningEffort.ExtraHigh -> R.string.hud_extra
}

internal val ChatModelOption.unavailableReason get() = when {
    model.backend == RecognitionBackend.Local -> R.string.provider_not_downloaded
    model.backend == RecognitionBackend.Cloud && model.id.startsWith("gemma-", true) -> R.string.hud_photo_only
    else -> R.string.hud_locked
}

@Composable
private fun OptionTag(option: ChatModelOption) {
    val label = option.effort?.label ?: when {
        option.custom -> R.string.hud_custom
        option.model.backend == RecognitionBackend.XAI -> R.string.hud_text
        else -> R.string.provider_local_short
    }
    val colors = hudColors()
    Text(
        stringResource(label), fontSize = 13.sp, lineHeight = 20.sp, color = colors.text,
        modifier = Modifier.background(colors.muted.copy(.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}

@Composable
internal fun ModelPill(
    option: ChatModelOption?,
    expanded: Boolean,
    enabled: Boolean,
    compact: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = hudColors()
    val action = stringResource(if (expanded) R.string.hud_dismiss else R.string.hud_switch)
    Row(
        modifier.hudPanel(colors, if (expanded) HudPanel.PillOpen else HudPanel.Pill)
            .clip(RoundedCornerShape(11.dp))
            .clickable(enabled = enabled, role = Role.DropdownList, onClickLabel = action, onClick = onToggle)
            .heightIn(min = 48.dp).padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 5.dp),
    ) {
        if (option != null) {
            Box {
                option.Mark(Modifier.size(if (compact) 18.dp else 22.dp))
                Spacer(Modifier.size(6.dp).align(Alignment.BottomStart)
                    .background(if (option.available) colors.success else colors.amber, CircleShape))
            }
        }
        FlowRow(
            Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                option?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.hud_models),
                color = colors.text, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold,
                maxLines = if (option?.custom == true) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
            )
            if (option != null && option.available && !option.custom) OptionTag(option)
        }
        Icon(Icons.Filled.KeyboardArrowDown, null,
            Modifier.size(if (compact) 16.dp else 19.dp).rotate(if (expanded) 180f else 0f), colors.ice)
    }
}

@Composable
internal fun ChatModelPicker(
    directory: ChatModelDirectory,
    categoryCount: Int,
    onSelect: (ChatModel, ReasoningEffort?) -> Unit,
    onRefresh: () -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = hudColors()
    val title = stringResource(R.string.hud_models)
    var submenu by remember { mutableStateOf<ChatModel?>(null) }
    var info by remember { mutableStateOf<ChatModelOption?>(null) }
    val target = submenu?.let(directory::find)?.takeIf { it.available && it.effort != null }
    BackHandler { if (target != null) submenu = null else onDismiss() }
    BoxWithConstraints(
        modifier.widthIn(max = 360.dp).fillMaxWidth().heightIn(max = 624.dp)
            .semantics { paneTitle = title }
            .drawBehind {
                val x = size.width * .295f
                val d = 7.dp.toPx()
                val pointer = Path().apply {
                    moveTo(x - d, size.height - 1)
                    lineTo(x, size.height + d)
                    lineTo(x + d, size.height - 1)
                }
                drawPath(pointer, if (colors.dark) Color(0xff0c182f) else Color(0xffedf6ff))
                drawPath(pointer, colors.cyan.copy(.6f), style = Stroke(1.dp.toPx()))
            },
    ) {
        // On short screens scroll the entire panel so fixed controls cannot squeeze out the list.
        val compact = maxHeight < 310.dp * LocalDensity.current.fontScale
        val scroll = rememberScrollState()
        Column(
            Modifier.fillMaxSize().hudPanel(colors, HudPanel.Directory)
                .then(if (target == null) Modifier else Modifier.clearAndSetSemantics {})
                .then(if (compact) Modifier.verticalScroll(scroll) else Modifier),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 17.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Layers, null, tint = colors.cyan)
                Text(title, Modifier.weight(1f), color = colors.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.hud_instant), color = colors.muted, fontSize = 13.sp)
                var rotation by remember { mutableFloatStateOf(0f) }
                val angle by animateFloatAsState(rotation, label = "refresh")
                IconButton(onClick = { rotation += 360f; onRefresh() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Refresh, stringResource(R.string.hud_refresh), Modifier.rotate(angle), colors.ice)
                }
            }
            HorizontalDivider(color = colors.rule)
            Column(
                Modifier.then(if (compact) Modifier else Modifier.weight(1f).verticalScroll(scroll))
                    .padding(horizontal = 10.dp),
            ) {
                directory.groups.entries.forEachIndexed { index, (provider, options) ->
                    ProviderHeading(index + 1, provider)
                    options.sortedBy { names.keys.indexOf(it.model.id).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
                        .forEach { item ->
                            val selected = item.available && directory.active.model == item.model
                            ModelRow(
                                item, selected,
                                onClick = {
                                    if (selected && item.effort != null) submenu = item.model
                                    else onSelect(item.model, null)
                                },
                                onInfo = { info = item },
                                onEffort = { submenu = item.model },
                            )
                        }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = colors.rule)
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onManage)
                    .heightIn(min = 48.dp).padding(horizontal = 17.dp),
                horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Settings, null, tint = colors.ice)
                Text(stringResource(R.string.hud_manage), Modifier.weight(1f), color = colors.text,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.ice)
            }
            HorizontalDivider(color = colors.rule)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 15.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
            ) {
                Spacer(Modifier.size(6.dp).background(colors.success, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.hud_status, categoryCount, HealthCategory.entries.size),
                    color = colors.muted, fontSize = 13.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
            }
        }
        if (target != null) {
            Box(
                Modifier.matchParentSize().background(colors.dim, RoundedCornerShape(14.dp))
                    .clickable(remember { MutableInteractionSource() }, indication = null,
                        onClickLabel = stringResource(R.string.a11y_back)) { submenu = null },
            )
            EffortPanel(
                target, directory.geminiPaidConfirmed, onBack = { submenu = null },
                onChoose = { onSelect(target.model, it) },
                modifier = Modifier.align(Alignment.BottomEnd)
                    .padding(start = 16.dp, bottom = if (maxHeight >= 500.dp) 44.dp else 0.dp),
            )
        }
    }
    info?.let { item ->
        val description = when {
            item.custom -> R.string.hud_info_custom
            item.model.backend == RecognitionBackend.Cloud -> R.string.hud_info_gemini
            item.model.backend == RecognitionBackend.OpenAI -> R.string.hud_info_openai
            item.model.backend == RecognitionBackend.Anthropic -> R.string.hud_info_anthropic
            item.model.backend == RecognitionBackend.XAI -> R.string.hud_info_xai
            else -> R.string.hud_info_local
        }
        AlertDialog(
            onDismissRequest = { info = null }, title = { Text(item.title) },
            text = { Text(stringResource(description) + "\n\n" + item.model.id, fontSize = 17.sp, lineHeight = 26.sp) },
            confirmButton = {
                TextButton(onClick = { info = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_close))
                }
            },
        )
    }
}

@Composable
private fun ProviderHeading(number: Int, provider: RecognitionBackend) {
    val colors = hudColors()
    val label = when (provider) {
        RecognitionBackend.Cloud -> R.string.hud_gemini
        RecognitionBackend.OpenAI -> R.string.hud_openai
        RecognitionBackend.XAI -> R.string.hud_xai
        RecognitionBackend.Anthropic -> R.string.hud_anthropic
        RecognitionBackend.Local -> R.string.hud_local
        RecognitionBackend.AICore -> R.string.provider_aicore
    }
    Row(Modifier.padding(horizontal = 9.dp).heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("0$number // " + stringResource(label), fontFamily = FontFamily.Monospace,
            fontSize = 13.sp, letterSpacing = 1.sp, color = colors.cyan, fontWeight = FontWeight.Bold)
        Spacer(Modifier.padding(start = 10.dp).weight(1f).height(1.dp)
            .background(Brush.horizontalGradient(listOf(colors.rule, Color.Transparent))))
    }
}

@Composable
private fun ModelRow(
    option: ChatModelOption,
    selected: Boolean,
    onClick: () -> Unit,
    onInfo: () -> Unit,
    onEffort: () -> Unit,
) {
    val colors = hudColors()
    val id = option.model.id
    val available = option.available
    val foreground = if (selected) colors.amber else if (available) colors.text else colors.muted
    val selection = if (selected) Modifier.hudPanel(colors, HudPanel.Selected) else Modifier
    Row(Modifier.fillMaxWidth().then(selection), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).testTag("chat.model.$id")
                .then(if (available) Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick)
                    else Modifier.clickable(role = Role.Button, onClick = onClick))
                .heightIn(min = 48.dp).padding(start = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            option.Mark(Modifier.size(22.dp).alpha(if (available) 1f else .56f))
            Column(Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp), itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(option.title, fontSize = 15.sp, lineHeight = 22.sp, color = foreground,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)
                    if (available) {
                        OptionTag(option)
                        if (id in newModels && !option.custom) {
                            Text(stringResource(R.string.hud_new), color = colors.cyan,
                                fontWeight = FontWeight.Bold, fontSize = 12.sp, lineHeight = 18.sp,
                                modifier = Modifier.background(colors.cyan.copy(.08f), CircleShape)
                                    .border(1.dp, colors.cyan.copy(.32f), CircleShape).padding(horizontal = 6.dp))
                        }
                    }
                }
                if (!available) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(option.unavailableReason), color = colors.muted, fontSize = 13.sp)
                        Text(stringResource(R.string.hud_settings) + " ›", color = colors.cyan, fontSize = 13.sp)
                    }
                }
            }
        }
        IconButton(onClick = onInfo, modifier = Modifier.size(48.dp).testTag("chat.info.$id")) {
            Icon(Icons.Outlined.Info, stringResource(R.string.hud_info, option.title), Modifier.size(20.dp), colors.muted)
        }
        if (selected) SelectionMark()
        if (available && option.effort != null) {
            IconButton(onClick = onEffort, modifier = Modifier.size(48.dp).testTag("chat.effort.$id")) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    stringResource(R.string.hud_choose_effort, option.title), tint = foreground)
            }
        } else if (selected) Spacer(Modifier.width(8.dp))
    }
    if (!selected) HorizontalDivider(Modifier.padding(start = 38.dp, end = 8.dp), color = colors.rule)
}

@Composable
private fun SelectionMark() {
    val colors = hudColors()
    Icon(Icons.Filled.Check, null, Modifier.size(20.dp).background(colors.amber, CircleShape).padding(2.dp),
        tint = colors.onAccent)
}

@Composable
private fun EffortPanel(
    option: ChatModelOption,
    paid: Boolean,
    onBack: () -> Unit,
    onChoose: (ReasoningEffort) -> Unit,
    modifier: Modifier,
) {
    val colors = hudColors()
    val subtitle = stringResource(R.string.hud_effort)
    Column(
        modifier.fillMaxWidth().drawBehind {
            val pin = Offset(size.width - 24.dp.toPx(), -12.dp.toPx())
            drawLine(colors.amber, pin, pin.copy(y = 0f), 1.dp.toPx())
            drawCircle(colors.amber, 3.dp.toPx(), pin)
        }.hudPanel(colors, HudPanel.Effort).semantics { paneTitle = subtitle }
            .verticalScroll(rememberScrollState()).padding(horizontal = 11.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(end = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.a11y_back), tint = colors.ice)
            }
            Column(Modifier.weight(1f)) {
                Text(option.title, color = colors.text, fontSize = 19.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                Text(subtitle, color = colors.ice, fontSize = 14.sp, lineHeight = 22.sp)
            }
            option.Mark(Modifier.size(46.dp).drawBehind {
                drawCircle(colors.cyan.copy(.45f), style = Stroke(1.dp.toPx()))
                repeat(32) { i ->
                    rotate(11.25f * i) {
                        drawLine(colors.cyan, Offset(center.x, 0f), Offset(center.x, 3.dp.toPx()), 1.dp.toPx())
                    }
                }
            }.padding(9.dp))
        }
        ReasoningEffort.entries.forEach { level ->
            val detail = when (level) {
                ReasoningEffort.Low -> R.string.hud_low_detail
                ReasoningEffort.Medium -> R.string.hud_medium_detail
                ReasoningEffort.High -> R.string.hud_high_detail
                ReasoningEffort.ExtraHigh -> if (supportsExtraHigh(option.model.backend, option.model.id)) {
                    R.string.hud_extra_detail
                } else R.string.hud_extra_limited
            }
            EffortRow(level, level == option.effort, stringResource(detail)) { onChoose(level) }
        }
        HorizontalDivider(color = colors.rule)
        Column(
            Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(vertical = 10.dp, horizontal = 5.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(stringResource(R.string.hud_effort_note), color = colors.muted,
                fontSize = 14.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
            if (option.model.backend == RecognitionBackend.Cloud) {
                val status = if (paid) colors.success else colors.amber
                Row(
                    Modifier.padding(top = 7.dp).border(1.dp, status.copy(.45f), CircleShape)
                        .background(status.copy(.06f), CircleShape).padding(horizontal = 10.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (paid) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), status)
                    Text(stringResource(if (paid) R.string.hud_paid else R.string.hud_confirm),
                        color = status, fontSize = 13.sp, lineHeight = 20.sp)
                }
            }
        }
    }
}

@Composable
private fun EffortRow(level: ReasoningEffort, selected: Boolean, detail: String, onClick: () -> Unit) {
    val colors = hudColors()
    val accent = if (selected) colors.amber else colors.text
    val label = stringResource(level.label)
    val english = stringArrayResource(R.array.hud_english_levels)[level.ordinal]
    val highlight = if (selected) Modifier.hudPanel(colors, HudPanel.Selected).drawBehind {
        drawLine(colors.amber, Offset(0f, 15.dp.toPx()), Offset(0f, size.height - 15.dp.toPx()), 2.dp.toPx())
    } else Modifier
    Column(
        Modifier.fillMaxWidth().then(highlight).clip(RoundedCornerShape(10.dp)).testTag("chat.level.${level.name}")
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text(label, color = accent, fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
                if (english != label) Text(english, color = if (selected) accent else colors.ice,
                    fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                if (selected) SelectionMark()
            }
            EffortMeter(level.ordinal + 1, selected)
        }
        Text(detail, color = colors.text, fontSize = 15.sp, lineHeight = 23.sp)
    }
    if (!selected) HorizontalDivider(Modifier.padding(horizontal = 12.dp), color = colors.rule)
}
