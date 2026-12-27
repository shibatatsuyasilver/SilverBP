package com.silverbp.android.ui.capture

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.silverbp.android.R
import com.silverbp.android.recognition.RecognitionReadiness
import com.silverbp.android.ui.components.ModelLoadBanner
import com.silverbp.android.ui.theme.AppSpacing
import com.silverbp.android.ui.theme.PillShape

// Fixed contrast over photos in both themes, independent of the camera's exposure.
private val CameraScrim = Color.Black.copy(alpha = 0.78f)
private val FrameShade = Color.Black.copy(alpha = 0.34f)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CameraControls(
    aspectRatio: Float,
    hasPermission: Boolean,
    readiness: RecognitionReadiness,
    analyzing: String?,
    error: String?,
    guidance: String,
    icon: ImageVector,
    onClose: () -> Unit,
    onPickPhoto: () -> Unit,
    onManualEntry: (() -> Unit)?,
    onRequestPermission: () -> Unit,
    onRetry: () -> Unit,
    onManualAfterError: () -> Unit,
    onShutter: () -> Unit,
    shutterLabel: String = stringResource(R.string.capture_button),
    galleryLabel: String = stringResource(R.string.pick_from_library),
    manualLabel: String = stringResource(R.string.manual_entry),
) {
    if (analyzing != null) {
        Column(
            modifier = Modifier.fillMaxSize().background(CameraScrim),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap, Alignment.CenterVertically),
        ) {
            CircularProgressIndicator(color = Color.White)
            Text(analyzing, color = Color.White)
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().background(FrameShade).statusBarsPadding().padding(AppSpacing.itemGap),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(AppSpacing.tight),
        ) {
            CameraButton(stringResource(R.string.cancel), onClose)
            Box(
                modifier = Modifier.size(AppSpacing.touchTarget).clip(CircleShape)
                    .background(CameraScrim)
                    .clickable(enabled = readiness.ready, role = Role.Button, onClick = onPickPhoto),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Image, contentDescription = galleryLabel, tint = Color.White,
                    modifier = Modifier.alpha(if (readiness.ready) 1f else 0.5f),
                )
            }
            if (onManualEntry != null) CameraButton(stringResource(R.string.manual_entry), onManualEntry)
        }
        // Allocate the frame its own space so long reminders never obscure the meter.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val showFrame = hasPermission && error == null
            val hintLimit = if (showFrame && readiness.ready) maxHeight * 0.4f else maxHeight
            Column(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = hintLimit)
                        .background(FrameShade).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                ) {
                    if (readiness.showModelBanner) {
                        ModelLoadBanner(phase = readiness.phase)
                        CameraHint(stringResource(R.string.capture_model_needed_hint), icon)
                    }
                    val restriction = readiness.photoRestriction
                    if (restriction != null) CameraHint(stringResource(restriction), icon)
                    else if (showFrame) CameraHint(guidance, icon)
                    if (error != null || !hasPermission) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(AppSpacing.screenH)
                                .background(CameraScrim, MaterialTheme.shapes.medium).padding(AppSpacing.cardPadding),
                            verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                        ) {
                            if (error == null) {
                                Text(stringResource(R.string.camera_permission_title), color = Color.White,
                                    style = MaterialTheme.typography.titleLarge)
                            }
                            Text(error ?: stringResource(R.string.camera_permission_body), color = Color.White)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                                verticalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
                            ) {
                                CameraButton(stringResource(R.string.retry), if (error != null) onRetry else onRequestPermission)
                                val manual = if (error != null) onManualAfterError else onManualEntry
                                if (manual != null) CameraButton(manualLabel, manual, filled = true)
                            }
                        }
                    }
                }
                if (showFrame) ViewfinderOverlay(Modifier.fillMaxWidth().weight(1f), aspectRatio)
            }
        }
        Box(
            modifier = Modifier.fillMaxWidth().background(FrameShade).navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            if (hasPermission) CameraShutter(
                label = shutterLabel,
                onClick = onShutter,
                enabled = readiness.ready,
                modifier = Modifier.padding(vertical = AppSpacing.screenV),
            )
        }
    }
}

@Composable
private fun CameraButton(text: String, onClick: () -> Unit, filled: Boolean = false) {
    Box(
        modifier = Modifier.clip(PillShape).background(if (filled) Color.White else CameraScrim)
            .clickable(role = Role.Button, onClick = onClick)
            .sizeIn(minWidth = AppSpacing.touchTarget, minHeight = AppSpacing.touchTarget)
            .padding(horizontal = AppSpacing.sectionGap, vertical = AppSpacing.itemGap),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (filled) Color.Black else Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun CameraHint(text: String, icon: ImageVector) {
    Row(
        modifier = Modifier.padding(horizontal = AppSpacing.screenH)
            .background(CameraScrim, MaterialTheme.shapes.medium).padding(AppSpacing.sectionGap),
        horizontalArrangement = Arrangement.spacedBy(AppSpacing.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White)
        Text(text, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CameraShutter(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier.size(84.dp).alpha(if (enabled) 1f else 0.5f)
            .clip(CircleShape).background(Color.Black)
            .border(4.dp, Color.White, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(9.dp).background(Color.White, CircleShape),
    )
}

@Composable
private fun ViewfinderOverlay(modifier: Modifier, aspectRatio: Float) {
    Canvas(modifier) {
        val width = minOf(size.width * 0.84f, size.height * 0.88f * aspectRatio)
        val height = width / aspectRatio
        val window = Rect(center - Offset(width, height) / 2f, Size(width, height))
        clipRect(window.left, window.top, window.right, window.bottom, ClipOp.Difference) {
            drawRect(FrameShade)
        }
        val length = minOf(48.dp.toPx(), minOf(width, height) / 3f)
        val corners = Path()
        for (dx in listOf(-1, 1)) {
            for (dy in listOf(-1, 1)) {
                val x = center.x + width * dx / 2f
                val y = center.y + height * dy / 2f
                corners.moveTo(x - dx * length, y)
                corners.lineTo(x - dx * length / 2f, y)
                corners.quadraticTo(x, y, x, y - dy * length / 2f)
                corners.lineTo(x, y - dy * length)
            }
        }
        drawPath(corners, CameraScrim, style = Stroke(7.dp.toPx(), cap = StrokeCap.Round))
        drawPath(corners, Color.White, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
    }
}
