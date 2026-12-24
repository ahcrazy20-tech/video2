package com.ahcrazy.video2

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertTextContains
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.data.dubbing.DUB_STALE_MS
import com.ahcrazy.video2.data.dubbing.DubLineMark
import com.ahcrazy.video2.data.dubbing.DubProgressRecord
import com.ahcrazy.video2.data.dubbing.DubResume
import com.ahcrazy.video2.data.dubbing.DubRow
import com.ahcrazy.video2.data.dubbing.DubRunState
import com.ahcrazy.video2.data.dubbing.DubStatus
import com.ahcrazy.video2.data.dubbing.buildDubRow
import com.ahcrazy.video2.data.dubbing.classifyDub
import com.ahcrazy.video2.data.dubbing.dubMarksFromJson
import com.ahcrazy.video2.data.dubbing.dubMarksToJson
import com.ahcrazy.video2.data.dubbing.orderDubRows
import com.ahcrazy.video2.data.dubbing.quotaResetFor
import com.ahcrazy.video2.ui.dubbing.DubCard
import com.ahcrazy.video2.ui.dubbing.formatDubTime
import com.ahcrazy.video2.ui.theme.Video2Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h680dp-port", application = Video2Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DubbingControlTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val temp = TemporaryFolder()

    private val now = 10_000_000L
    private fun video(id: String = "v1") = SavedVideo(id = id, title = "فيلم", sourceUrl = "https://x/y.mp4", localPath = "/x/y.mp4")
    private fun marks(n: Int) = (1..n).map { DubLineMark(it, "take-$it.wav", 2_000L) }

    @Test fun countsOnlyLinesWhoseSavedAudioStillExists() {
        val record = DubProgressRecord(marks(4), DubRunState.PAUSED, updatedAt = now)
        val row = buildDubRow(video(), record, { it in setOf("take-1.wav", "take-2.wav", "take-4.wav") }, 0L, now)
        assertEquals(3, row.doneLines)
        assertEquals(4, row.totalLines)
        assertEquals(75, row.percent)
        assertEquals(6.0, row.doneSec, 0.0)
        assertEquals(8.0, row.totalSec, 0.0)
        assertEquals(DubStatus.PAUSED, row.status)
        assertTrue(row.canContinue)
    }

    @Test fun aVideoWithNothingSavedIsNotStartedAndOffersStart() {
        val row = buildDubRow(video(), null, { false }, 0L, now)
        assertEquals(DubStatus.NOT_STARTED, row.status)
        assertEquals(0, row.percent)
    }

    @Test fun aRenderThatStoppedReportingIsShownPausedNotRunning() {
        val fresh = DubProgressRecord(marks(4), DubRunState.RUNNING, updatedAt = now - 1_000)
        val stale = fresh.copy(updatedAt = now - DUB_STALE_MS - 1)
        assertEquals(DubStatus.RUNNING, buildDubRow(video(), fresh, { it == "take-1.wav" }, 0L, now).status)
        assertEquals(DubStatus.PAUSED, buildDubRow(video(), stale, { it == "take-1.wav" }, 0L, now).status)
    }

    @Test fun aFullyDubbedVideoWhoseLastStateWriteWasLostIsComplete() {
        val stale = now - DUB_STALE_MS - 1
        assertEquals(DubStatus.COMPLETE, classifyDub(112, DubRunState.RUNNING, true, 0, 0L, 0L, stale, now, 112))
        assertEquals(DubStatus.COMPLETE, classifyDub(112, DubRunState.PAUSED, true, 0, 0L, 0L, stale, now, 112))
        assertEquals(DubStatus.PARTIAL, classifyDub(112, DubRunState.FAILED, true, 2, 0L, 0L, stale, now, 112))
        // Still paused when lines are missing, when there is no dub file, or when the saved dub is only a partial preview.
        assertEquals(DubStatus.PAUSED, classifyDub(100, DubRunState.RUNNING, true, 0, 0L, 0L, stale, now, 112))
        // 375 of 425 lines but marked done / no state: not complete, Continue must show
        assertEquals(DubStatus.PAUSED, classifyDub(375, DubRunState.DONE, true, 0, 0L, 0L, stale, now, 425))
        assertEquals(DubStatus.PAUSED, classifyDub(375, null, true, 0, 0L, 0L, stale, now, 425))
        assertEquals(DubStatus.PAUSED, classifyDub(112, DubRunState.RUNNING, false, 0, 0L, 0L, stale, now, 112))
        assertEquals(DubStatus.PAUSED, classifyDub(112, DubRunState.RUNNING, true, 0, 0L, 0L, stale, now, 112, partialDub = true))
        assertEquals(DubStatus.RUNNING, classifyDub(112, DubRunState.RUNNING, true, 0, 0L, 0L, now - 1000, now, 112))
    }

    @Test fun waitingShowsTheCountdownTargetAndAQuotaFailureWaitsForTheReset() {
        val waiting = DubProgressRecord(marks(2), DubRunState.WAITING, retryAtMs = now + 60_000, updatedAt = now)
        val row = buildDubRow(video(), waiting, { false }, 0L, now)
        assertEquals(DubStatus.WAITING, row.status)
        assertEquals(now + 60_000, row.waitUntilMs)
        val failed = DubProgressRecord(marks(2), DubRunState.FAILED, issue = DubIssue.GEMINI_LIMIT.name, updatedAt = now - 1_000_000)
        assertEquals(DubStatus.FAILED, buildDubRow(video(), failed, { false }, 0L, now).status)
        val quota = buildDubRow(video(), failed, { false }, now + 3_600_000, now)
        assertEquals(DubStatus.WAITING, quota.status)
        assertEquals(now + 3_600_000, quota.waitUntilMs)
        assertEquals(DubIssue.GEMINI_LIMIT, quota.issue)
    }

    @Test fun aFinishedDubIsCompleteOrPartialWhenCuesWereSkipped() {
        val dub = temp.newFile("dub.wav")
        val saved = video().copy(dubbedAudioPath = dub.absolutePath)
        val done = DubProgressRecord(marks(3), DubRunState.DONE, skipped = emptyList(), updatedAt = now)
        assertEquals(DubStatus.COMPLETE, buildDubRow(saved, done, { true }, 0L, now).status)
        val skipped = done.copy(skipped = listOf(2))
        val row = buildDubRow(saved, skipped, { true }, 0L, now)
        assertEquals(DubStatus.PARTIAL, row.status)
        assertEquals(1, row.skipped)
        // A dub saved by another provider has no checkpoint, but it is still complete.
        assertEquals(DubStatus.COMPLETE, buildDubRow(saved, null, { false }, 0L, now).status)
    }

    @Test fun quotaResetOnlyAppliesWhenEveryKeyIsParkedForSpeech() {
        val parked = mapOf("gemini-a:SPEECH" to now + 5_000, "gemini2-b:SPEECH" to now + 9_000, "gemini-a:SCENE" to now + 1)
        assertEquals(now + 5_000, quotaResetFor(parked, listOf("gemini-a", "gemini2-b"), now))
        assertEquals(0L, quotaResetFor(parked, listOf("gemini-a", "gemini2-b", "gemini3-c"), now))
        assertEquals(0L, quotaResetFor(parked, emptyList(), now))
    }

    @Test fun activeVideosComeFirstAndNotStartedLast() {
        fun row(id: String, status: DubStatus, at: Long) = DubRow(video(id), status, 0, 0, 0.0, 0.0, 0, null, 0L, false, null, at)
        val ordered = orderDubRows(listOf(row("a", DubStatus.NOT_STARTED, 0), row("b", DubStatus.PAUSED, 1), row("c", DubStatus.PAUSED, 5)))
        assertEquals(listOf("c", "b", "a"), ordered.map { it.video.id })
    }

    @Test fun aLineSpokenByABackupVoiceCountsAsDone() {
        val marks = listOf(DubLineMark(1, "take-1.wav", 2_000L, "take-1b.wav"), DubLineMark(2, "take-2.wav", 2_000L, "take-2b.wav"))
        val back = dubMarksFromJson(org.json.JSONObject(dubMarksToJson(marks).toString()))
        assertEquals(marks, back)
        val row = buildDubRow(video(), DubProgressRecord(back, DubRunState.PAUSED, updatedAt = now), { it in setOf("take-1.wav", "take-2b.wav") }, 0L, now)
        assertEquals(2, row.doneLines)
    }

    @Test fun progressMarksSurviveJsonAndRejectPathLikeNames() {
        val json = dubMarksToJson(marks(2) + DubLineMark(3, "../evil", 1))
        val back = dubMarksFromJson(org.json.JSONObject(json.toString()))
        assertEquals(marks(2), back)
    }

    @Test fun theCheckpointFolderRemembersTheRunStateAndKeepsSkippedCues() {
        val resume = DubResume(temp.newFolder("resume"), { now })
        assertEquals(null, resume.readProgress())
        resume.recordState(DubRunState.DONE, skipped = listOf(4, 9))
        resume.recordState(DubRunState.WAITING, retryAtMs = now + 5_000)
        val record = requireNotNull(resume.readProgress())
        assertEquals(DubRunState.WAITING, record.state)
        assertEquals(now + 5_000, record.retryAtMs)
        assertEquals(listOf(4, 9), record.skipped)
        resume.clear()
        assertEquals(null, resume.readProgress())
    }

    @Test fun formatsDurationsAsMinutesAndHours() {
        assertEquals("0:00", formatDubTime(0.0))
        assertEquals("12:05", formatDubTime(725.0))
        assertEquals("1:01:01", formatDubTime(3661.0))
    }

    @Test fun theCardShowsProgressAndContinueResumesWhileRestartAsksFirst() {
        val row = buildDubRow(video(), DubProgressRecord(marks(4), DubRunState.PAUSED, updatedAt = now), { it != "take-4.wav" }, 0L, now)
        var continued = 0
        var restarted = 0
        compose.setContent { Video2Theme(rtl = true) {
            DubCard(row, true, onContinue = { continued++ }, onPlay = {}, onRestart = { restarted++ }, onRemoveAudio = {})
        } }
        compose.onNodeWithTag("dubcontrol.status.v1").assertIsDisplayed().assertTextContains("75%", substring = true)
        compose.onNodeWithTag("dubcontrol.counts.v1").assertTextContains("3 من 4", substring = true)
        compose.onNodeWithTag("dubcontrol.continue.v1").performClick()
        compose.onNodeWithTag("dubcontrol.restart.v1").performClick()
        compose.runOnIdle { assertEquals(1, continued); assertEquals(1, restarted) }
    }
}
