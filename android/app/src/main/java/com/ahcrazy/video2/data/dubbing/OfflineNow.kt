package com.ahcrazy.video2.data.dubbing

/**
 * "Continue with the phone's own voices": set by the button on the dubbing control screen for one video, so the next
 * Gemini dub of that video speaks the lines Gemini cannot (quota spent) with the downloaded offline voices only
 * (male voices for men, female for women), instead of waiting for quota or going to Edge/other cloud voices.
 */
internal object OfflineNow {
    @Volatile var videoId: String? = null
    fun isFor(id: String) = videoId == id
}
