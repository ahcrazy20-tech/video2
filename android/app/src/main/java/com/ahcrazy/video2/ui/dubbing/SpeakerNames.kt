package com.ahcrazy.video2.ui.dubbing

import android.content.Context

/** Names the user gave to the speakers of one video ("أحمد", "سارة"), kept on the phone. Only labels: voices are untouched. */
internal class SpeakerNames(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("speaker-names", Context.MODE_PRIVATE)

    private fun key(video: String, speaker: Int) = "${video.hashCode().toUInt().toString(16)}:$speaker"

    fun get(video: String, speaker: Int): String? = prefs.getString(key(video, speaker), null)?.takeIf { it.isNotBlank() }

    /** A blank name removes the label. */
    fun set(video: String, speaker: Int, name: String) {
        val clean = name.trim().take(24)
        prefs.edit().apply { if (clean.isEmpty()) remove(key(video, speaker)) else putString(key(video, speaker), clean) }.apply()
    }
}
