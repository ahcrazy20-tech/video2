package com.ahcrazy.video2

import com.ahcrazy.video2.data.dubbing.GoogleTtsConfig
import com.ahcrazy.video2.data.dubbing.googleLocaleFor
import com.ahcrazy.video2.data.dubbing.googleTtsBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleCloudTtsTest {
    @Test fun mapsLanguagesToGoogleLocales() {
        assertEquals("ar-XA", googleLocaleFor("ar"))
        assertEquals("cmn-CN", googleLocaleFor("zh"))
        assertNull(googleLocaleFor("fa"))
    }

    @Test fun bodyKeepsGenderAndSeparatesSameGenderSpeakersByPitch() {
        val man = googleTtsBody("مرحبا", "ar-XA", false, 0)
        assertEquals("MALE", man.getJSONObject("voice").getString("ssmlGender"))
        assertEquals("LINEAR16", man.getJSONObject("audioConfig").getString("audioEncoding"))
        val woman = googleTtsBody("مرحبا", "ar-XA", true, 0)
        assertEquals("FEMALE", woman.getJSONObject("voice").getString("ssmlGender"))
        assertNotEquals(man.getJSONObject("audioConfig").getDouble("pitch"), googleTtsBody("x", "ar-XA", false, 1).getJSONObject("audioConfig").getDouble("pitch"), 0.0)
    }

    @Test fun keyGoesInAHeaderNotTheUrlAndNeverInToString() {
        val config = GoogleTtsConfig.from("AIzaSyExampleExampleExample1234")!!
        val request = config.request(googleTtsBody("x", "en-US", true, 0))
        assertEquals("AIzaSyExampleExampleExample1234", request.header("x-goog-api-key"))
        assertTrue(!request.url.toString().contains("AIza"))
        assertTrue(!config.toString().contains("AIza"))
        assertNull(GoogleTtsConfig.from("short"))
    }
}
