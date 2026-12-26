package com.ahcrazy.video2.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ahcrazy.video2.core.util.SkyDrift
import kotlinx.coroutines.delay

enum class Video2Appearance(val id: String, val ar: String, val en: String, val swatch: Color, val ink: Color) {
    GALAXY("galaxy", "جلاكسي", "Galaxy", Color(0xFF4B77F3), Color(0xFF0D1731)),
    NEBULA("nebula", "سديم", "Nebula", Color(0xFF9C60E7), Color(0xFF1D1335)),
    CLASSIC("classic", "كلاسيك", "Classic", Color(0xFFD95F65), Color(0xFF171F2C)),
    PLUM("plum", "برقوق", "Plum", Color(0xFFB45FE0), Color(0xFF1E0C2A)),
    AURORA("aurora", "شفق", "Aurora", Color(0xFF2FC4A8), Color(0xFF07191C)),
    SUNSET("sunset", "غروب", "Sunset", Color(0xFFF2683F), Color(0xFF200E13)),
    OCEAN("ocean", "محيط", "Ocean", Color(0xFF2493DA), Color(0xFF051722)),
    EMERALD("emerald", "زمرد", "Emerald", Color(0xFF38B76A), Color(0xFF08160E)),
    MIDNIGHT("midnight", "منتصف الليل", "Midnight", Color(0xFF7B67F0), Color(0xFF000000)),
    ROSE("rose", "ورد", "Rose", Color(0xFFE5628A), Color(0xFF210B16)),
    AMBER("amber", "عنبر", "Amber", Color(0xFFE8A62E), Color(0xFF1B1306)),
    SLATE("slate", "أردوازي", "Slate", Color(0xFF7C93AD), Color(0xFF0E1319));

    companion object { fun fromStored(id: String?) = entries.firstOrNull { it.id == id } ?: GALAXY }
}

private data class Palette(
    val bg: Color, val top: Color, val card: Color, val soft: Color,
    val accent: Color, val button: Color, val outline: Color, val glass: Boolean = true
)
private val galaxy = Palette(Color(0xFF080E1E), Color(0xFF192D54), Color(0xFF14213B), Color(0xFF243658),
    Color(0xFFB2C9FF), Color(0xFF395DC6), Color(0xFF536991))
private val nebula = Palette(Color(0xFF110D20), Color(0xFF33204F), Color(0xFF211934), Color(0xFF35254F),
    Color(0xFFE1C5FF), Color(0xFF7042BA), Color(0xFF71598D))
private val classic = Palette(Color(0xFF0C111A), Color(0xFF0C111A), Color(0xFF171F2C), Color(0xFF202B3B),
    Color(0xFFFF827D), Color(0xFFA83643), Color(0xFF52647C), glass = false)
private val plum = Palette(Color(0xFF16081F), Color(0xFF4A1F5E), Color(0xFF2A1636), Color(0xFF3F2253),
    Color(0xFFF0B6FF), Color(0xFF9B4DCA), Color(0xFF7E5C95))
private val aurora = Palette(Color(0xFF05151A), Color(0xFF0F4F4C), Color(0xFF0D2A2D), Color(0xFF18423F),
    Color(0xFF7FF0D2), Color(0xFF1F9E88), Color(0xFF4C8A86))
private val sunset = Palette(Color(0xFF1A0B10), Color(0xFF5F2538), Color(0xFF2C1519), Color(0xFF49252C),
    Color(0xFFFFB38A), Color(0xFFD9553F), Color(0xFF94605F))
private val ocean = Palette(Color(0xFF03121C), Color(0xFF0B4D70), Color(0xFF0A2638), Color(0xFF133C57),
    Color(0xFF8FD8FF), Color(0xFF1E7FC0), Color(0xFF4F85A6))
private val emerald = Palette(Color(0xFF06120B), Color(0xFF14522F), Color(0xFF0F2619), Color(0xFF1B402B),
    Color(0xFFA6F5B5), Color(0xFF2E9F5B), Color(0xFF50886A))
private val midnight = Palette(Color(0xFF000000), Color(0xFF14102B), Color(0xFF0F0F17), Color(0xFF1A1A26),
    Color(0xFFC4B5FD), Color(0xFF6D5AE6), Color(0xFF55527A))
private val rose = Palette(Color(0xFF1A0910), Color(0xFF5A1F3A), Color(0xFF2B1320), Color(0xFF47233A),
    Color(0xFFFFB3C8), Color(0xFFC93D6B), Color(0xFF93566F))
private val amber = Palette(Color(0xFF140E04), Color(0xFF55380C), Color(0xFF241A0A), Color(0xFF3D2C12),
    Color(0xFFFFD58A), Color(0xFFB87812), Color(0xFF8C7040))
private val slate = Palette(Color(0xFF0A0F14), Color(0xFF1E2A38), Color(0xFF141C26), Color(0xFF212C3A),
    Color(0xFFB7CBE0), Color(0xFF4A6A8C), Color(0xFF5E7186), glass = false)
private val LocalPalette = staticCompositionLocalOf { galaxy }

object V2 {
    val Bg @Composable @ReadOnlyComposable get() = LocalPalette.current.bg
    val Card @Composable @ReadOnlyComposable get() = LocalPalette.current.card
    val CardSoft @Composable @ReadOnlyComposable get() = LocalPalette.current.soft
    val Accent @Composable @ReadOnlyComposable get() = LocalPalette.current.accent
    val Action @Composable @ReadOnlyComposable get() = LocalPalette.current.button
    val Outline @Composable @ReadOnlyComposable get() = LocalPalette.current.outline
    val Text = Color(0xFFF3F6FF)
    val TextDim = Color(0xFFB9C8E2)
    val Danger = Color(0xFFFF9EAA)
    val Gold = Color(0xFFFFD48B)
    val Mint = Color(0xFF89EBCE)
    val Sky = Color(0xFFACCBFF)
    val Divider = Color(0x2EBACBEB)
}

/** Fixed star positions as fractions of the screen, so they never jump between frames. */
private val stars = java.util.Random(7).let { random ->
    List(90) { floatArrayOf(random.nextFloat(), random.nextFloat(), random.nextFloat()) }
}

/**
 * The themed sky: gradients, two soft glows that drift slowly, and stars. No blur.
 *
 * It is drawn in a layer of its own. A drift that redrew inside the same layer as the screens would re-record every screen's drawing
 * on every frame, all the time, for a movement nobody can see happening; in its own layer only this one picture is redrawn. The drift
 * moves about 15 steps a second (a 16 s sweep does not need 120 redraws a second) and stands still when [animate] is false: whenever
 * something covers the sky (the player, the browser), and while the app is in the background.
 */
@Composable
fun GalaxySky(modifier: Modifier = Modifier, animate: Boolean = true) {
    val p = LocalPalette.current
    if (!p.glass) { Box(modifier.background(p.bg)); return }
    val brush = remember(p) { Brush.verticalGradient(0f to p.top, 0.56f to p.bg, 1f to p.bg) }
    // A plain counter: an endless animation asks for a callback on every refresh of the display (120 a second), also between two steps.
    var step by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(animate, lifecycle) {
        // Animations switched off in the phone's settings: the sky stands still too.
        if (!animate || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(SkyDrift.STEP_MS)
                step = (step + 1) % SkyDrift.STEPS
            }
        }
    }
    Box(modifier.graphicsLayer { }.background(brush).drawWithCache {
        fun glow(color: Color, x: Float, y: Float, radius: Float) = Triple(
            Brush.radialGradient(listOf(color, Color.Transparent), Offset(size.width * x, size.height * y), radius),
            Offset(size.width * x, size.height * y), radius)
        val reach = size.maxDimension.coerceAtLeast(1f)
        val glows = listOf(glow(p.accent.copy(alpha = .15f), .92f, .06f, reach * .40f),
            glow(p.button.copy(alpha = .22f), .05f, .62f, reach * .48f),
            glow(p.top.copy(alpha = .55f), .55f, .95f, reach * .42f))
        onDrawBehind {
            val d = SkyDrift.at(step)
            glows.forEachIndexed { i, (shade, centre, radius) ->
                val sign = if (i == 1) 1f else -1f
                val phase = if (i == 2) 1f - d else d
                translate(left = sign * size.width * .18f * phase, top = size.height * .07f * (1f - 2f * phase) * sign) {
                    drawCircle(shade, radius, centre)
                }
            }
            stars.forEachIndexed { n, (x, y, size01) ->
                val twinkle = if (n % 3 == 0) .55f + .45f * d else if (n % 3 == 1) 1f - .45f * d else 1f
                drawCircle(Color.White.copy(alpha = (.10f + size01 * .30f) * twinkle), (.5f + size01).dp.toPx() * .8f,
                    Offset(x * size.width, y * size.height))
            }
        }
    })
}

@Composable
fun Modifier.glassSurface(shape: Shape, emphasized: Boolean = false): Modifier {
    val p = LocalPalette.current
    val fill = remember(p, emphasized) { Brush.verticalGradient(listOf(
        if (emphasized) p.top else p.soft.copy(alpha = .83f), p.card.copy(alpha = .96f))) }
    val edge = remember(p) { Brush.verticalGradient(listOf(Color.White.copy(alpha = .22f), p.outline.copy(alpha = .42f))) }
    return if (p.glass) clip(shape).background(fill).border(1.dp, edge, shape)
    else clip(shape).background(if (emphasized) p.soft else p.card)
}

private val Type = Typography(
    headlineMedium = TextStyle(fontSize = 26.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 19.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
)

@Composable
fun Video2Theme(rtl: Boolean = true, appearance: Video2Appearance = Video2Appearance.GALAXY, content: @Composable () -> Unit) {
    val palette = when (appearance) {
        Video2Appearance.GALAXY -> galaxy
        Video2Appearance.NEBULA -> nebula
        Video2Appearance.CLASSIC -> classic
        Video2Appearance.PLUM -> plum
        Video2Appearance.AURORA -> aurora
        Video2Appearance.SUNSET -> sunset
        Video2Appearance.OCEAN -> ocean
        Video2Appearance.EMERALD -> emerald
        Video2Appearance.MIDNIGHT -> midnight
        Video2Appearance.ROSE -> rose
        Video2Appearance.AMBER -> amber
        Video2Appearance.SLATE -> slate
    }
    val scheme = remember(palette) { darkColorScheme(
        primary = palette.accent, onPrimary = palette.bg, primaryContainer = palette.soft, onPrimaryContainer = V2.Text,
        secondary = V2.Sky, onSecondary = palette.bg, secondaryContainer = palette.soft, onSecondaryContainer = V2.Sky,
        tertiary = V2.Mint, onTertiary = palette.bg,
        background = palette.bg, surface = palette.card, onBackground = V2.Text, onSurface = V2.Text,
        surfaceVariant = palette.soft, surfaceContainer = palette.card, surfaceContainerHigh = palette.soft,
        onSurfaceVariant = V2.TextDim, outline = palette.outline, error = V2.Danger, onError = palette.bg
    ) }
    CompositionLocalProvider(
        LocalPalette provides palette,
        LocalLayoutDirection provides (if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr),
        LocalContentColor provides V2.Text
    ) { MaterialTheme(colorScheme = scheme, typography = Type, content = content) }
}
