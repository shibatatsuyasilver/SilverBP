package com.silverbp.android.ui.chat

import android.provider.Settings
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import com.silverbp.android.recognition.ReasoningEffort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

internal val LocalReduceMotion = staticCompositionLocalOf<Boolean?> { null }

@Composable
internal fun reducePickerMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return LocalReduceMotion.current ?: remember(resolver) {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
}

// Keep continuous animation values in the draw phase. The labels only need discrete index changes.
internal class CelestialCarousel(
    start: Int,
    private val last: Int,
    private val reduceMotion: Boolean,
    private val scope: CoroutineScope,
) {
    var position by mutableFloatStateOf(start.toFloat())
        private set
    // Keep the pointer handler stable during a drag. During a spring, follow the body on screen.
    private var dragAnchor by mutableStateOf<Int?>(null)
    val index by derivedStateOf { dragAnchor ?: position.roundToInt().coerceIn(0, last) }
    var scrub by mutableFloatStateOf(Float.NaN)
    var spin by mutableFloatStateOf(0f)
        private set
    var time by mutableFloatStateOf(0f)
        private set
    private var motion: Job? = null
    private var decay: Job? = null

    fun reset(index: Int) {
        motion?.cancel()
        decay?.cancel()
        dragAnchor = null
        position = index.coerceIn(0, last).toFloat()
        scrub = Float.NaN
        spin = 0f
    }

    fun settleOnVisibleBody() {
        if (motion?.isActive == true) move(0)
    }

    fun move(step: Int, velocity: Float = 0f) {
        motion?.cancel()
        val target = (index + step).coerceIn(0, last).toFloat()
        dragAnchor = null
        if (reduceMotion) {
            position = target
        } else {
            val speed = if (velocity.isFinite()) velocity.coerceIn(-5f, 5f) else 0f
            motion = scope.launch {
                animate(position, target, speed, spring(.79f, 210f)) { value, _ ->
                    position = value
                }
            }
        }
    }

    fun drag(offset: Float) {
        if (reduceMotion || !offset.isFinite()) return
        motion?.cancel()
        dragAnchor = index
        val next = index + offset.coerceIn(-1f, 1f)
        val bound = next.coerceIn(0f, last.toFloat())
        position = bound + (next - bound) * .17f
    }

    fun flare(strength: Float) {
        if (!strength.isFinite()) return
        decay?.cancel()
        spin = strength.coerceIn(0f, 1f)
    }

    fun releaseFlare() {
        if (reduceMotion) {
            spin = 0f
        } else {
            decay = scope.launch {
                animate(spin, 0f, animationSpec = spring(1f, 34f)) { value, _ -> spin = value }
            }
        }
    }

    suspend fun runClock() {
        var previous = withInfiniteAnimationFrameNanos { it }
        while (true) {
            val now = withInfiniteAnimationFrameNanos { it }
            val elapsed = ((now - previous) / 1_000_000_000f).coerceIn(0f, .05f)
            time += elapsed * (1f + 5f * spin)
            previous = now
        }
    }
}

@Composable
internal fun CelestialCarousel.Animate(enabled: Boolean) {
    LaunchedEffect(this, enabled) { if (enabled) runClock() }
}

/** Shared by drawing and hit testing, including on short screens where the stage scales down. */
internal class StageGeometry(width: Float, height: Float, density: Float, body: CelestialBody) {
    private val tile = body == CelestialBody.ElementTile
    val unit = minOf(density, width / 360f, height / if (tile) 304f else 257f)
    val spacing = width * if (tile) .516f else .55f

    fun containsBody(delta: Offset, body: CelestialBody): Boolean {
        val x = abs(delta.x) / unit
        val y = abs(delta.y) / unit
        return when (body) {
            CelestialBody.ElementTile -> x <= 78f && y <= 88f
            CelestialBody.BlackHole -> x * x / (156 * 156) + y * y / (68 * 68) <= 1f
            CelestialBody.Galaxy, CelestialBody.Nebula -> x <= 134f && y <= 92f
            else -> x * x + y * y <= 105f * 105f
        }
    }
}

/**
 * Decide the drag's intent at touch-down. A fast release can promote an effort scrub to a
 * flick, so only persist at pointer-up. Vertical pans stay available to the compact layout.
 */
internal fun Modifier.carouselGestures(
    carousel: CelestialCarousel,
    body: CelestialBody,
    levels: List<ReasoningEffort>,
    startProgress: Float,
    onTick: () -> Unit,
    onCommit: (ReasoningEffort) -> Unit,
    onConfirm: () -> Unit,
): Modifier {
    val centeredIndex = carousel.index
    return pointerInput(carousel, centeredIndex, startProgress, body, levels) {
        awaitEachGesture {
            val down = awaitFirstDown()
            // An animation frame can move the center before Compose replaces the old callbacks.
            if (carousel.index != centeredIndex) return@awaitEachGesture
            carousel.settleOnVisibleBody()
            val area = StageGeometry(size.width.toFloat(), size.height.toFloat(), density, body)
            val delta = down.position - Offset(size.width / 2f, size.height / 2f)
            val central = area.containsBody(delta, body)
            val decorative = central && body == CelestialBody.BlackHole
            val scrubbing = central && levels.isNotEmpty()
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var dragging = false
            var level = progressToEffort(startProgress, levels)
            var released = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.isConsumed || change.id != down.id) break
                    val translation = change.position - down.position
                    val dx = translation.x
                    tracker.addPosition(change.uptimeMillis, change.position)
                    if (!dragging && translation.getDistance() > viewConfiguration.touchSlop) {
                        if (abs(dx) <= abs(translation.y)) break
                        dragging = true
                    }
                    if (dragging) {
                        change.consume()
                        when {
                            decorative -> carousel.flare(abs(dx) / (area.unit * 98f))
                            scrubbing -> {
                                val fraction = applyScrubDelta(startProgress, dx, 116f * area.unit)
                                carousel.scrub = fraction
                                val next = progressToEffort(fraction, levels)
                                if (next != level) onTick()
                                level = next
                            }
                            else -> carousel.drag(-dx / area.spacing)
                        }
                    }
                    if (!change.pressed) {
                        change.consume()
                        released = true
                        val velocity = tracker.calculateVelocity().x
                        val flick = abs(velocity) > 950f * density
                        when {
                            !dragging && central -> onConfirm()
                            !dragging && abs(delta.x) > size.width * .35f -> carousel.move(delta.x.sign.toInt())
                            !dragging || decorative -> Unit
                            flick -> carousel.move(-velocity.sign.toInt(), -velocity / area.spacing)
                            scrubbing -> onCommit(level)
                            else -> carousel.move(if (abs(dx) > .24f * area.spacing) -dx.sign.toInt() else 0)
                        }
                        break
                    }
                }
            } finally {
                carousel.scrub = Float.NaN
                if (dragging && decorative) carousel.releaseFlare()
                if (dragging && !released && !scrubbing && !decorative) carousel.move(0)
            }
        }
    }
}
