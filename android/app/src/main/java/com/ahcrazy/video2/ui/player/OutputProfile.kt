package com.ahcrazy.video2.ui.player

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.content.Context

/** Where the sound ends up. The dub voice is lifted a little for the phone's small speaker and for a far-away TV. */
internal enum class OutputProfile(val id: String, val titleAr: String, val titleEn: String, val voiceGainMb: Int, val underScale: Float) {
    AUTO("auto", "تلقائي", "Automatic", 0, 1f),
    HEADPHONES("headphones", "سماعات", "Headphones", 0, 1f),
    PHONE("phone", "سماعة الموبايل", "Phone speaker", 500, 0.8f),
    TV("tv", "تلفزيون", "TV", 250, 0.9f);

    companion object {
        fun of(id: String?) = entries.firstOrNull { it.id == id } ?: AUTO

        /** The profile that fits the connected outputs (AudioDeviceInfo.TYPE_* values); [AUTO] is never returned. */
        fun detect(types: Collection<Int>): OutputProfile = when {
            types.any { it in TV_TYPES } -> TV
            types.any { it in HEADSET_TYPES } -> HEADPHONES
            else -> PHONE
        }

        private val TV_TYPES = setOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX)
        private val HEADSET_TYPES = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)

        fun current(ctx: Context): OutputProfile {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return PHONE
            return detect(am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type })
        }
    }

    /** The profile to apply: itself, or what the connected output suggests for [AUTO]. */
    fun resolved(detected: OutputProfile): OutputProfile = if (this == AUTO) detected else this
}

/** Applies the profile's gain to one audio session. Returns null when the device has no loudness effect. */
internal fun attachVoiceGain(audioSessionId: Int, profile: OutputProfile): LoudnessEnhancer? = runCatching {
    LoudnessEnhancer(audioSessionId).apply { setTargetGain(profile.voiceGainMb); enabled = profile.voiceGainMb > 0 }
}.getOrNull()
