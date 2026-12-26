package com.ahcrazy.video2.core.util

import kotlin.math.abs

/** Which way a finger moving over the picture is going; decided once, when the move starts. */
enum class GestureAxis { HORIZONTAL, VERTICAL }

/** The arithmetic behind the swipes on the picture (seek, brightness, volume). Pure so it can be tested without a screen. */
object PictureGesture {
    /** A mostly sideways move seeks; a mostly up/down move changes brightness or volume. A tie goes to up/down (it is the safer one). */
    fun axis(dx: Float, dy: Float): GestureAxis = if (abs(dx) > abs(dy) * 1.2f) GestureAxis.HORIZONTAL else GestureAxis.VERTICAL

    /** The left half of the picture is brightness, the right half is volume. */
    fun isBrightnessSide(x: Float, width: Float): Boolean = x < width / 2f

    /**
     * How far a swipe across the whole picture width moves the video: a quarter of its length, but at least a minute and at most five
     * (a 2-hour film moves 5 minutes, a 3-minute clip about a minute).
     */
    fun seekSpan(durationMs: Long): Long = (durationMs / 4).coerceIn(60_000L, 300_000L)

    /** Where a sideways drag of [dragPx] over a picture [widthPx] wide lands, kept inside the video. */
    fun seekTarget(startMs: Long, dragPx: Float, widthPx: Float, durationMs: Long): Long {
        if (widthPx <= 0f || durationMs <= 0L) return startMs
        val moved = (dragPx / widthPx * seekSpan(durationMs)).toLong()
        return (startMs + moved).coerceIn(0L, durationMs)
    }

    /** A level between 0 and 1 after dragging up by [upPx]; dragging across 80% of the picture height covers the whole range. */
    fun level(start: Float, upPx: Float, heightPx: Float): Float {
        if (heightPx <= 0f) return start.coerceIn(0f, 1f)
        return (start + upPx / (heightPx * 0.8f)).coerceIn(0f, 1f)
    }

    /** Whole-percent label of a level. */
    fun percent(level: Float): Int = (level.coerceIn(0f, 1f) * 100f + 0.5f).toInt()

    /** "+0:23" / "−1:05": the signed size of a seek, for the little indicator. */
    fun signedClock(deltaMs: Long): String {
        val total = abs(deltaMs) / 1000
        val text = String.format(java.util.Locale.ROOT, "%d:%02d", total / 60, total % 60)
        return (if (deltaMs < 0) "−" else "+") + text
    }
}
