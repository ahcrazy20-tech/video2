package com.ahcrazy.video2.core.util

import java.util.Locale

enum class CaptionColor(val id: String, val ar: String, val en: String, val argb: Long) {
    GOLD("gold", "ذهبي", "Gold", 0xFFFFD684), WHITE("white", "أبيض", "White", 0xFFFFFFFF),
    YELLOW("yellow", "أصفر", "Yellow", 0xFFFFEB3B), CYAN("cyan", "سماوي", "Cyan", 0xFF80DEEA),
    GREEN("green", "أخضر", "Green", 0xFFA5F0A0);
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: GOLD }
}

/** [alpha] of the black box behind each line; "none" uses an outline shadow instead. */
enum class CaptionBackground(val id: String, val ar: String, val en: String, val alpha: Float) {
    SOLID("solid", "داكنة", "Dark", .82f), LIGHT("light", "شفافة", "See-through", .45f), NONE("none", "بدون", "None", 0f);
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: SOLID }
}

enum class CaptionPosition(val id: String, val ar: String, val en: String) {
    BOTTOM("bottom", "تحت", "Bottom"), RAISED("raised", "أعلى شوية", "Raised"), TOP("top", "فوق", "Top");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: BOTTOM }
}

data class CaptionStyle(
    val color: CaptionColor = CaptionColor.GOLD, val background: CaptionBackground = CaptionBackground.SOLID,
    val position: CaptionPosition = CaptionPosition.BOTTOM
)

/** One-tap looks for the on-screen captions: text size plus colour, background and position. */
enum class CaptionTemplate(val ar: String, val en: String, val size: Int, val style: CaptionStyle) {
    CLASSIC("ذهبي كلاسيك", "Classic gold", 18, CaptionStyle(CaptionColor.GOLD, CaptionBackground.SOLID, CaptionPosition.BOTTOM)),
    CINEMA("سينمائي", "Cinema", 23, CaptionStyle(CaptionColor.WHITE, CaptionBackground.LIGHT, CaptionPosition.BOTTOM)),
    CLEAN("نظيف بدون خلفية", "Clean, no box", 18, CaptionStyle(CaptionColor.WHITE, CaptionBackground.NONE, CaptionPosition.BOTTOM)),
    BOLD("واضح جداً", "Extra clear", 28, CaptionStyle(CaptionColor.YELLOW, CaptionBackground.SOLID, CaptionPosition.BOTTOM)),
}

/** Positive offsets show subtitles later, negative ones earlier. */
object SubtitleOffset {
    private const val LIMIT_MS = 60_000L
    fun clamp(ms: Long) = ms.coerceIn(-LIMIT_MS, LIMIT_MS)
    /** The subtitle time to display while the video is at [positionMs]. */
    fun cueSeconds(positionMs: Long, offsetMs: Long) = (positionMs - offsetMs) / 1_000.0
    /** Where in the video a line that starts at [cueSec] is shown. */
    fun videoMs(cueSec: Double, offsetMs: Long) = (Math.round(cueSec * 1_000) + offsetMs).coerceAtLeast(0)
    fun label(ms: Long, ar: Boolean): String {
        if (ms == 0L) return if (ar) "مظبوط (٠)" else "No shift"
        val amount = String.format(Locale.ROOT, "%.2f", Math.abs(ms) / 1_000.0)
        return if (ms > 0) { if (ar) "متأخرة $amount ث" else "$amount s later" }
        else { if (ar) "بدري $amount ث" else "$amount s earlier" }
    }
}

/** A-B repeat: the first mark sets A, the second sets B, the third clears. */
data class RepeatSegment(val startMs: Long? = null, val endMs: Long? = null) {
    val active get() = startMs != null && endMs != null

    fun mark(positionMs: Long): RepeatSegment = when {
        active -> RepeatSegment()
        startMs == null || positionMs < startMs -> RepeatSegment(positionMs.coerceAtLeast(0))
        positionMs - startMs < MIN_LENGTH_MS -> this
        else -> copy(endMs = positionMs)
    }

    /** Where to jump back to once playback reaches B (or the video ends first). */
    fun jumpTarget(positionMs: Long, ended: Boolean): Long? =
        if (active && (ended || positionMs >= endMs!!)) startMs else null

    companion object { const val MIN_LENGTH_MS = 1_000L }
}
