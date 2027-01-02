package com.ahcrazy.video2.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Shrinks slightly while touched. It only watches the pointer, so clicks and scrolling are unchanged. */
fun Modifier.pressScale(pressedScale: Float = .97f): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) pressedScale else 1f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium), label = "press")
    val watch = pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            pressed = true
            waitForUpOrCancellation()
            pressed = false
        }
    }
    if (!pressed && scale == 1f) watch else watch.graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Keys of list rows that already faded in during this run, so a row that scrolls out and back in does not fade in a second time. */
private val appeared = object : LinkedHashMap<Any, Unit>(64, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Unit>?): Boolean = size > 400
}

/**
 * Fades and lifts content into place once, when it first appears. In a list pass the row's [key]: a row that scrolls out of view and
 * comes back is shown at once (before, every row faded in again each time it re-entered, which looked like flicker while scrolling),
 * and a finished row keeps no layer.
 */
fun Modifier.appear(delayMillis: Int = 0, key: Any? = null): Modifier = composed {
    val seen = remember(key) { key != null && appeared.containsKey(key) }
    val progress = remember(key) { Animatable(if (seen) 1f else 0f) }
    val finished by remember(progress) { derivedStateOf { progress.value >= 1f } }
    LaunchedEffect(key) {
        if (key != null) appeared[key] = Unit
        if (!seen) progress.animateTo(1f, tween(320, delayMillis = delayMillis, easing = FastOutSlowInEasing))
    }
    if (finished) Modifier
    else Modifier.graphicsLayer { alpha = progress.value; translationY = (1f - progress.value) * 18.dp.toPx() }
}

/** Slides a whole screen up into place with a soft spring (like a full player sheet opening). Runs once per appearance. */
fun Modifier.screenEnter(fade: Boolean = true): Modifier = composed {
    val progress = remember { Animatable(0f) }
    val finished by remember(progress) { derivedStateOf { progress.value >= 1f && !progress.isRunning } }
    LaunchedEffect(Unit) { progress.animateTo(1f, spring(dampingRatio = .86f, stiffness = Spring.StiffnessMediumLow)) }
    if (finished) Modifier
    else graphicsLayer {
        val p = progress.value
        if (fade) alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * size.height * .07f
    }
}

/** Bouncing level bars (the "now playing" look). Static and low when [active] is false, so an idle screen draws nothing new. */
@Composable
fun EqualizerBars(active: Boolean, modifier: Modifier = Modifier, color: Color = V2.Accent, bars: Int = 4) {
    if (!active) {
        Canvas(modifier.height(16.dp).widthIn(min = (bars * 5).dp)) {
            val gap = 2.dp.toPx()
            val w = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(1f)
            val h = size.height * .22f
            for (i in 0 until bars) {
                drawRoundRect(color, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(w / 2f))
            }
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "eq")
    val levels = List(bars) { i ->
        transition.animateFloat(.25f, 1f,
            infiniteRepeatable(tween(420 + i * 137, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "bar$i")
    }
    Canvas(modifier.height(16.dp).widthIn(min = (bars * 5).dp)) {
        val gap = 2.dp.toPx()
        val w = ((size.width - gap * (bars - 1)) / bars).coerceAtLeast(1f)
        levels.forEachIndexed { i, level ->
            val h = size.height * level.value
            val x = i * (w + gap)
            drawRoundRect(color, Offset(x, size.height - h), Size(w, h), CornerRadius(w / 2f))
        }
    }
}

/** A rounded progress line that glides between values; it fills from the reading side. */
@Composable
fun GlowProgress(progress: Float, modifier: Modifier = Modifier) {
    val target = progress.coerceIn(0f, 1f)
    val shown by animateFloatAsState(target, tween(600, easing = FastOutSlowInEasing), label = "progress")
    val accent = V2.Accent
    val mint = V2.Mint
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.height(6.dp).progressSemantics(target)) {
        val y = size.height / 2f
        val inset = y
        val width = (size.width - inset * 2).coerceAtLeast(0f)
        drawLine(Color.White.copy(alpha = .12f), Offset(inset, y), Offset(inset + width, y), size.height, StrokeCap.Round)
        if (shown > 0f) {
            val from = if (rtl) inset + width else inset
            val to = if (rtl) from - width * shown else from + width * shown
            drawLine(Brush.horizontalGradient(if (rtl) listOf(mint, accent) else listOf(accent, mint),
                startX = minOf(from, to), endX = maxOf(from, to) + 1f), Offset(from, y), Offset(to, y), size.height, StrokeCap.Round)
        }
    }
}

/** Large screen heading tinted from white to the theme accent. */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    val brush = Brush.linearGradient(listOf(V2.Text, V2.Accent))
    Text(text, modifier, style = MaterialTheme.typography.headlineMedium.copy(brush = brush))
}

/** One-time opening: a ring sweeps around the name while it scales in, then the whole thing fades away. */
@Composable
fun KadrSplash(onDone: () -> Unit) {
    val spin = remember { Animatable(0f) }
    val pop = remember { Animatable(0f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        launch { pop.animateTo(1f, spring(dampingRatio = .6f, stiffness = Spring.StiffnessMedium)) }
        spin.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
        fade.animateTo(0f, tween(130))
        onDone()
    }
    val accent = V2.Accent
    val mint = V2.Mint
    val bg = V2.Bg
    androidx.compose.foundation.layout.Box(
        // A tap skips it. It is about 0.45 s long: on the phone the first screen is ready after 0.1 s, the rest of the start is this.
        Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }.background(bg).pointerInput(Unit) { detectTapGestures { onDone() } },
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        Canvas(Modifier.size(170.dp).graphicsLayer { rotationZ = spin.value * 360f; scaleX = pop.value; scaleY = pop.value }) {
            val stroke = 6.dp.toPx()
            drawArc(Brush.sweepGradient(listOf(Color.Transparent, accent, mint, Color.Transparent)), 0f, 360f * spin.value.coerceAtLeast(.02f),
                false, Offset(stroke, stroke), Size(size.width - stroke * 2, size.height - stroke * 2),
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round))
        }
        androidx.compose.material3.Text("كادر", fontSize = 40.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value; alpha = pop.value.coerceIn(0f, 1f) },
            style = MaterialTheme.typography.headlineMedium.copy(fontSize = 40.sp, brush = Brush.linearGradient(listOf(V2.Text, accent))))
    }
}
