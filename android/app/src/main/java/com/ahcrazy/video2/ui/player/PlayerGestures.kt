package com.ahcrazy.video2.ui.player

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.ahcrazy.video2.core.util.GestureAxis
import com.ahcrazy.video2.core.util.MagicDuration
import com.ahcrazy.video2.core.util.PictureGesture
import com.ahcrazy.video2.ui.theme.V2

/** What the small indicator in the middle of the picture shows while a finger is on it. */
internal sealed interface GestureHud {
    data class Brightness(val percent: Int) : GestureHud
    data class Volume(val percent: Int) : GestureHud
    data class Seek(val targetMs: Long, val deltaMs: Long) : GestureHud
    data object Fast : GestureHud
}

/** What the swipes on the picture can reach: the video position, the screen brightness, the system volume and the indicator. */
internal class PictureGestures(
    val enabled: Boolean,
    val canSeek: Boolean,
    val positionMs: () -> Long,
    val durationMs: () -> Long,
    val brightness: () -> Float,
    val setBrightness: (Float) -> Unit,
    val volume: () -> Float,
    val setVolume: (Float) -> Unit,
    val commitSeek: (Long) -> Unit,
    val hud: (GestureHud?) -> Unit,
)

/**
 * Swipes over the picture: sideways seeks, up/down on the left half changes the screen brightness and on the right half the volume.
 * A swipe that starts at the very edge is left to Android's own back gesture.
 */
@Composable
internal fun Modifier.pictureGestures(gestures: PictureGestures): Modifier {
    val current by rememberUpdatedState(gestures)
    return pointerInput(gestures.enabled) {
        if (!gestures.enabled) return@pointerInput
        val edge = 24.dp.toPx()
        var ignore = false
        var axis: GestureAxis? = null
        var total = Offset.Zero
        var startX = 0f
        var brightnessSide = true
        var startLevel = 0f
        var startMs = 0L
        var pendingMs: Long? = null
        detectDragGestures(
            onDragStart = { start ->
                startX = start.x
                ignore = start.x < edge || start.x > size.width - edge
                axis = null
                total = Offset.Zero
                pendingMs = null
            },
            onDragEnd = {
                pendingMs?.let { current.commitSeek(it) }
                pendingMs = null
                axis = null
                current.hud(null)
            },
            onDragCancel = {
                pendingMs = null
                axis = null
                current.hud(null)
            },
        ) { change, amount ->
            if (ignore) return@detectDragGestures
            total += amount
            if (axis == null) {
                if (total.getDistance() < 6f) return@detectDragGestures
                val chosen = PictureGesture.axis(total.x, total.y)
                if (chosen == GestureAxis.HORIZONTAL && (!current.canSeek || current.durationMs() <= 0L)) { ignore = true; return@detectDragGestures }
                axis = chosen
                startMs = current.positionMs()
                brightnessSide = PictureGesture.isBrightnessSide(startX, size.width.toFloat())
                startLevel = if (brightnessSide) current.brightness() else current.volume()
            }
            change.consume()
            if (axis == GestureAxis.HORIZONTAL) {
                val target = PictureGesture.seekTarget(startMs, total.x, size.width.toFloat(), current.durationMs())
                pendingMs = target
                current.hud(GestureHud.Seek(target, target - startMs))
            } else {
                val level = PictureGesture.level(startLevel, -total.y, size.height.toFloat())
                if (brightnessSide) {
                    current.setBrightness(level)
                    current.hud(GestureHud.Brightness(PictureGesture.percent(level)))
                } else {
                    current.setVolume(level)
                    current.hud(GestureHud.Volume(PictureGesture.percent(level)))
                }
            }
        }
    }
}

@Composable
internal fun GestureIndicator(hud: GestureHud) {
    val (icon, text) = when (hud) {
        is GestureHud.Brightness -> Icons.Filled.BrightnessMedium to "${hud.percent}%"
        is GestureHud.Volume -> (if (hud.percent == 0) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp) to "${hud.percent}%"
        is GestureHud.Seek -> (if (hud.deltaMs < 0) Icons.Filled.FastRewind else Icons.Filled.FastForward) to
            "${MagicDuration.format(hud.targetMs / 1000.0)}  (${PictureGesture.signedClock(hud.deltaMs)})"
        GestureHud.Fast -> Icons.Filled.FastForward to "2×"
    }
    Surface(shape = RoundedCornerShape(14.dp), color = Color(0xB3000000)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(22.dp), tint = V2.Mint)
            Text(text, Modifier.padding(start = 8.dp), color = Color.White)
        }
    }
}
