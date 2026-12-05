package com.ahcrazy.video2

import android.media.AudioDeviceInfo
import com.ahcrazy.video2.ui.player.OutputProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutputProfileTest {
    @Test fun detectsTheOutputFromConnectedDevices() {
        assertEquals(OutputProfile.PHONE, OutputProfile.detect(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertEquals(OutputProfile.HEADPHONES, OutputProfile.detect(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        assertEquals(OutputProfile.TV, OutputProfile.detect(listOf(AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_WIRED_HEADSET)))
    }

    @Test fun autoFollowsTheDetectionAndOthersAreFixed() {
        assertEquals(OutputProfile.TV, OutputProfile.AUTO.resolved(OutputProfile.TV))
        assertEquals(OutputProfile.PHONE, OutputProfile.PHONE.resolved(OutputProfile.HEADPHONES))
        assertEquals(OutputProfile.AUTO, OutputProfile.of("nope"))
    }

    @Test fun gainsStayModestAndHeadphonesAreUntouched() {
        assertEquals(0, OutputProfile.HEADPHONES.voiceGainMb)
        assertTrue(OutputProfile.entries.all { it.voiceGainMb <= 600 })
    }
}
