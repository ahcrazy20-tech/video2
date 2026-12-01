package com.ahcrazy.video2

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.ahcrazy.video2.core.dubbing.DubProvider
import com.ahcrazy.video2.core.dubbing.GeminiOptions
import com.ahcrazy.video2.core.dubbing.planDub
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.dubbing.DubSource
import com.ahcrazy.video2.data.dubbing.GeminiAttempt
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiRoutingEvent
import com.ahcrazy.video2.data.dubbing.GeminiTask
import com.ahcrazy.video2.data.dubbing.cooldownText
import com.ahcrazy.video2.data.dubbing.describe
import com.ahcrazy.video2.data.dubbing.withEvent
import com.ahcrazy.video2.ui.dubbing.DubbingPanel
import com.ahcrazy.video2.ui.dubbing.DubbingPanelState
import com.ahcrazy.video2.ui.dubbing.GeminiPanelState
import com.ahcrazy.video2.ui.theme.Video2Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h680dp-port", application = Video2Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeminiResumeButtonTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dubSource = DubSource(planDub(listOf(SubCue(1, 3.0, 5.0, "hello"))), "en", true, File("sample.srt"), 0, 0)

    /** The regression: the Resume button used to be drawn but its click was never connected to anything. */
    @Test fun resumeAndRetryNowButtonsReachTheirHandlers() {
        var resumed = 0
        var retried = 0
        val busy = GeminiRoutingEvent.Overloaded(GeminiTask.SCENE, GeminiDubModel.DIRECT, 0, 5)
        compose.setContent {
            Video2Theme(rtl = true) {
                DubbingPanel("t", true, DubbingPanelState(dubSource, null,
                    gemini = GeminiPanelState(configured = true, savedSteps = 6, keyCount = 5,
                        attempts = listOf(GeminiAttempt(1, busy)), canRetryNow = true)),
                    onPreview = {}, onStopPreview = {}, onSave = {}, onCancelSave = {}, onChoiceChanged = {}, onRefresh = {},
                    onSettings = {}, onInstall = {}, initialProvider = DubProvider.GEMINI,
                    onGeminiResume = { resumed++ }, onGeminiRetryNow = { retried++ })
            }
        }
        compose.onNodeWithTag("dubbing.gemini.attempt").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("dubbing.gemini.resume").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithTag("dubbing.gemini.retryNow").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, resumed); assertEquals(1, retried) }
    }

    @Test fun attemptLogKeepsTheNewestLinesAndFoldsQuickDuplicates() {
        val busy = GeminiRoutingEvent.Overloaded(GeminiTask.SCENE, GeminiDubModel.DIRECT, 0, 2)
        var log = emptyList<GeminiAttempt>()
        log = log.withEvent(busy, 1_000).withEvent(busy, 2_000) // same event two seconds later: folded
        assertEquals(1, log.size)
        log = log.withEvent(null, 3_000)
        assertEquals(1, log.size)
        repeat(20) { log = log.withEvent(GeminiRoutingEvent.KeySwitched(GeminiTask.SCENE, it, it + 1, 30), 10_000L + it * 5_000) }
        assertEquals(12, log.size)
        assertTrue(log.last().describe(false).contains("Switched key 20"))
        assertTrue(GeminiAttempt(0, busy).describe(true).contains("503"))
    }

    @Test fun cooldownMessageShowsTheSoonestKeyAndStaysEmptyWhenNothingIsParked() {
        assertEquals("", cooldownText(null, true))
        assertEquals("", cooldownText(0, false))
        assertTrue(cooldownText(90_000, false).contains("2 min"))
        assertTrue(cooldownText(30_000, false).contains("30 s"))
        assertTrue(cooldownText(5 * 3_600_000L, false).contains("5 h"))
    }
}
