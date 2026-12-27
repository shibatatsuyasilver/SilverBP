package com.silverbp.android.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverbp.android.R
import com.silverbp.android.recognition.ProviderConnectionResult
import com.silverbp.android.recognition.RecognitionBackend
import com.silverbp.android.settings.UserSettings
import com.silverbp.android.ui.theme.AppSpacing
import kotlinx.coroutines.launch

internal val deckProviders = listOf(
    RecognitionBackend.Cloud, RecognitionBackend.OpenAI, RecognitionBackend.Anthropic,
    RecognitionBackend.XAI, RecognitionBackend.Local,
)

@Composable
internal fun RecognitionBackend.providerName(): String = stringResource(
    when (this) {
        RecognitionBackend.Cloud -> R.string.provider_gemini
        RecognitionBackend.OpenAI -> R.string.provider_openai
        RecognitionBackend.Anthropic -> R.string.provider_anthropic
        RecognitionBackend.XAI -> R.string.provider_xai
        RecognitionBackend.Local -> R.string.provider_local_gemma
        RecognitionBackend.AICore -> R.string.provider_aicore
    },
)

@Composable
internal fun ProviderNavigation(active: RecognitionBackend, onClose: () -> Unit) {
    val iconOnly = LocalDensity.current.fontScale > 1.3f
    val back = stringResource(R.string.a11y_back)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            Modifier.frosted(24.dp).clickable(role = Role.Button, onClick = onClose)
                .heightIn(min = AppSpacing.touchTarget)
                .padding(start = if (iconOnly) 12.dp else 9.dp, end = if (iconOnly) 12.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, if (iconOnly) back else null)
            if (!iconOnly) Text(back, style = MaterialTheme.typography.titleSmall)
        }
        Row(
            Modifier.weight(1f, fill = false).padding(start = 8.dp).frosted(24.dp)
                .heightIn(min = 42.dp).padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(if (active.isCloud) Icons.Outlined.Cloud else Icons.Outlined.PhoneAndroid, null, Modifier.size(19.dp))
            Text(stringResource(R.string.provider_in_use, active.providerName()), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun ProviderDeck(
    pager: PagerState,
    settings: UserSettings,
    localDownloaded: Boolean,
    model: String,
    testing: Boolean,
    result: ProviderConnectionResult?,
    selectedTileFocus: FocusRequester,
    onAction: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    fun browse(page: Int) {
        scope.launch { pager.animateScrollToPage(page) }
    }
    fun configured(provider: RecognitionBackend) =
        if (provider.isCloud) settings.hasProviderKey(provider) else localDownloaded

    val selected = pager.currentPage
    val fontScale = LocalDensity.current.fontScale
    Column(Modifier.padding(horizontal = 22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_recognition_section),
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.displaySmall, fontSize = 32.sp, lineHeight = 42.sp,
            )
            Text(
                stringResource(R.string.provider_counter, selected + 1, deckProviders.size),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(stringResource(R.string.provider_hint), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 360.dp
        val inset = if (narrow) 12.dp else 18.dp
        val trailing = if (narrow) 42.dp else 65.dp
        val lastWidth = maxWidth - inset * 2
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxWidth().padding(start = inset)
                .nestedScroll(singleCardDrag(pager)).testTag("providers.deck"),
            contentPadding = PaddingValues(end = trailing),
            pageSpacing = 11.dp,
        ) { index ->
            val provider = deckProviders[index]
            if (index == selected) {
                // Use the trailing space on the final page, which has no next-card preview.
                val width = if (index == deckProviders.lastIndex) {
                    Modifier.wrapContentSize(Alignment.CenterStart, unbounded = true).requiredWidth(lastWidth)
                } else Modifier.fillMaxWidth()
                ProviderHero(
                    provider, provider == settings.recognitionBackend,
                    configured(provider), model, testing, result, onAction, width,
                )
            } else {
                ProviderPreview(provider, compact = narrow, onClick = { browse(index) })
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp).selectableGroup()) {
        val gap = 7.dp
        // Reserve room for the longest localized label plus both 8 dp insets. On a phone
        // the second row stretches to fill its width, so no tab is clipped or offscreen.
        val minTileWidth = 74.dp * fontScale + 16.dp
        val columns = listOf(5, 3, 2).firstOrNull { minTileWidth * it + gap * (it - 1) <= maxWidth } ?: 1
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            deckProviders.chunked(columns).forEach { row ->
                val tileWidth = (this@BoxWithConstraints.maxWidth - gap * (row.size - 1)) / row.size
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { provider ->
                        val index = deckProviders.indexOf(provider)
                        ProviderTile(
                            provider, selected == index, configured(provider),
                            compact = tileWidth / fontScale < 88.dp,
                            onClick = { browse(index) },
                            modifier = Modifier.weight(1f).then(
                                if (selected == index) Modifier.focusRequester(selectedTileFocus) else Modifier,
                            ),
                        )
                    }
                }
            }
        }
    }
}

// The viewport is wider than the page. Keep a single drag within one page
// so a long swipe cannot cross a card and then fling past the next one.
@Composable
private fun singleCardDrag(pager: PagerState): NestedScrollConnection {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) -1f else 1f
    return remember(pager, direction) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.x == 0f) return Offset.Zero
                val stride = pager.layoutInfo.pageSize + pager.layoutInfo.pageSpacing
                val limit = (stride - 1).coerceAtLeast(0).toFloat()
                val position = (pager.currentPage - pager.settledPage + pager.currentPageOffsetFraction) * stride
                val target = position + available.x * direction
                val excess = target - target.coerceIn(-limit, limit)
                return Offset(excess * direction, 0f)
            }
        }
    }
}

@Composable
private fun ProviderPreview(provider: RecognitionBackend, compact: Boolean, onClick: () -> Unit) {
    val palette = provider.palette()
    // The leading mark fits in the peek. The name comes into view horizontally during a drag.
    Row(
        Modifier.fillMaxWidth().height(234.dp).aurora(palette, providerDark, preview = true)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (compact) 4.dp else 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ProviderMark(provider, palette.mark, Modifier.size(if (compact) 23.dp else 32.dp))
        Text(provider.providerName(), color = palette.ink, style = MaterialTheme.typography.titleLarge)
    }
}

@StringRes
private fun configurationLabel(cloud: Boolean, configured: Boolean) = when {
    !cloud -> if (configured) R.string.model_chip_downloaded else R.string.provider_not_downloaded
    configured -> R.string.provider_saved_key
    else -> R.string.provider_no_key
}

@Composable
private fun ProviderTile(
    provider: RecognitionBackend,
    selected: Boolean,
    configured: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val palette = provider.palette()
    Column(
        modifier.testTag("providers.select.${provider.name}").frosted(20.dp, palette.mark.takeIf { selected })
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 84.dp).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ProviderMark(provider, palette.mark, Modifier.size(22.dp))
        Text(
            if (compact && provider == RecognitionBackend.Local) stringResource(R.string.provider_local_short)
            else provider.providerName(),
            color = if (selected) palette.ink else colors.onSurface,
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            autoSize = TextAutoSize.StepBased(11.sp, 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(configurationLabel(provider.isCloud, configured)), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, autoSize = TextAutoSize.StepBased(11.sp, 13.sp),
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ProviderHero(
    provider: RecognitionBackend,
    active: Boolean,
    configured: Boolean,
    model: String,
    testing: Boolean,
    result: ProviderConnectionResult?,
    onAction: () -> Unit,
    modifier: Modifier,
) {
    val palette = provider.palette()
    BoxWithConstraints(modifier.aurora(palette, providerDark, preview = false)) {
        val compact = maxWidth < 295.dp
        val stackActions = maxWidth / LocalDensity.current.fontScale < 278.dp
        val medallion = (maxWidth * 0.31f).coerceAtMost(104.dp)
        val stacked = maxWidth / LocalDensity.current.fontScale < 245.dp
        val inset = if (compact) 12.dp else 18.dp
        Column(
            Modifier.fillMaxWidth().heightIn(min = 262.dp).padding(top = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.padding(start = inset + 4.dp, end = inset).frosted(20.dp)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(if (active) Icons.Filled.Check else Icons.Outlined.Info, null, Modifier.size(16.dp), tint = palette.ink)
                Text(
                    stringResource(if (active) R.string.provider_active else R.string.provider_preview),
                    style = MaterialTheme.typography.labelSmall, color = palette.ink, fontWeight = FontWeight.Bold,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(start = inset + 4.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                    if (stacked) ProviderMark(provider, palette.ink, Modifier.size(64.dp), medallion = true)
                    Text(
                        provider.providerName(), color = palette.ink, style = MaterialTheme.typography.displaySmall,
                        autoSize = TextAutoSize.StepBased(22.sp, 36.sp), letterSpacing = (-0.8).sp, lineHeight = 42.sp,
                        maxLines = if (stacked) 2 else 1,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        model, color = palette.ink, fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(
                            when {
                                provider == RecognitionBackend.XAI -> R.string.provider_xai_capabilities
                                provider.isCloud -> R.string.provider_cloud
                                else -> R.string.provider_device
                            },
                        ),
                        color = palette.ink, style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!stacked) {
                    ProviderMark(provider, palette.ink, Modifier.size(medallion), medallion = true)
                }
            }
            HeroActions(
                provider = provider, configured = configured, testing = testing, result = result,
                stacked = stackActions, ink = palette.ink, onAction = onAction,
                modifier = Modifier.fillMaxWidth().padding(horizontal = inset),
            )
        }
    }
}

@Composable
private fun HeroActions(
    provider: RecognitionBackend,
    configured: Boolean,
    testing: Boolean,
    result: ProviderConnectionResult?,
    stacked: Boolean,
    ink: Color,
    onAction: () -> Unit,
    modifier: Modifier,
) {
    val cloud = provider.isCloud
    val status = when {
        testing -> R.string.provider_testing
        result == null -> configurationLabel(cloud, configured)
        result == ProviderConnectionResult.Connected && provider == RecognitionBackend.XAI -> R.string.provider_xai_connected
        result == ProviderConnectionResult.Connected -> R.string.provider_connected
        result == ProviderConnectionResult.Rejected -> R.string.provider_rejected
        result == ProviderConnectionResult.ModelUnavailable -> R.string.provider_unavailable
        result == ProviderConnectionResult.RateLimited -> R.string.provider_limited
        else -> R.string.provider_failed
    }
    val good = configured && (result == null || result == ProviderConnectionResult.Connected)
    val label: @Composable () -> Unit = {
        Row(
            Modifier.padding(start = 7.dp, end = 2.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(8.dp).background(if (good) Color(0xFF1BA476) else Color(0xFFE49129), CircleShape))
            Text(stringResource(status), style = MaterialTheme.typography.labelSmall, color = ink)
        }
    }
    val action: @Composable () -> Unit = {
        val (icon, title) = when {
            !cloud -> Icons.Outlined.Info to R.string.provider_details
            configured -> Icons.Outlined.MonitorHeart to R.string.provider_test
            else -> Icons.Outlined.Key to R.string.provider_add_key
        }
        Box(
            Modifier.testTag(if (cloud && configured) "providers.test" else "providers.configure")
                .clip(CircleShape).clickable(enabled = !testing, role = Role.Button, onClick = onAction)
                .heightIn(min = AppSpacing.touchTarget),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.background(ink, CircleShape)
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(icon, null, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.surface)
                Text(stringResource(title), color = MaterialTheme.colorScheme.surface, style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }
    }
    val strip = modifier.frosted(28.dp).padding(horizontal = 6.dp, vertical = 1.dp)
    if (stacked) {
        Column(strip.padding(top = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            label()
            action()
        }
    } else {
        Row(strip, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { label() }
            action()
        }
    }
}
