package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.DetectedMedia
import com.ahcrazy.video2.core.model.DownloadState
import com.ahcrazy.video2.core.model.MediaKind
import com.ahcrazy.video2.core.model.MediaProblem
import com.ahcrazy.video2.data.DownloadManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class DownloadAccessTest {
    @Test fun restartRecoversPublishedVideoButLeavesPartialDownloadPaused() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication() as Video2Application
        val ids = List(2) { java.util.UUID.randomUUID().toString() }
        val rows = ids.joinToString(",", "[", "]") { id ->
            """{"id":"$id","state":"RUNNING","media":{"url":"https://example.org/$id.mp4","kind":"MP4","title":"clip"}}"""
        }
        File(app.filesDir, "download-jobs.json").writeText(rows)
        val finalFile = File(app.library.videosDir, "${ids[0]}.mp4").apply { writeText("published") }
        val part = File(app.filesDir, "DownloadParts/${ids[1]}/file.part").apply { parentFile!!.mkdirs(); writeText("partial") }
        val manager = DownloadManager(app, app.library)
        val jobs = withTimeout(5000) { manager.jobs.first { list -> list.any { it.id == ids[0] && it.state == DownloadState.COMPLETED } } }
        assertEquals(finalFile.absolutePath, app.library.byId(ids[0])?.localPath)
        assertEquals(DownloadState.PAUSED, jobs.single { it.id == ids[1] }.state)
        assertNull(app.library.byId(ids[1]))
        assertTrue(part.exists())
    }

    @Test fun moreThan128GrowingRangesFinishWithoutTruncation() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication() as Video2Application
        MockWebServer().use { server ->
            val bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom00000000".toByteArray() + ByteArray(16 * 129)
            for (start in bytes.indices step 16) {
                val end = minOf(start + 16, bytes.size)
                server.enqueue(MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes $start-${end - 1}/${bytes.size}")
                    .setHeader("Content-Type", "video/mp4").setHeader("ETag", "\"stable\"")
                    .setBody(Buffer().write(bytes, start, end - start)))
            }
            val job = app.downloads.enqueue(DetectedMedia(server.url("/long.mp4").toString(), "long", MediaKind.MP4))
            val jobs = withTimeout(30000) { app.downloads.jobs.first { list -> list.any { it.id == job.id && !it.state.isBusy } } }
            val finished = jobs.single { it.id == job.id }
            assertEquals(finished.errorMessage, DownloadState.COMPLETED, finished.state)
            assertArrayEquals(bytes, File(requireNotNull(finished.destPath)).readBytes())
        }
    }

    @Test fun aServerThatRejectsResumeCanStillServeTheSameFileInOneFullRequest() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication() as Video2Application
        MockWebServer().use { server ->
            // A short container prefix suffices to exercise the transfer; this isn't a decoder test.
            val complete = byteArrayOf(0, 0, 0, 24) + "ftypisom00000000remaining-bytes".toByteArray()
            server.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-15/${complete.size}")
                .setHeader("Content-Type", "video/mp4").setHeader("ETag", "\"stable\"").setBody(Buffer().write(complete, 0, 16)))
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(Buffer().write(complete)))
            val remote = server.url("/authorized.mp4?sig=a%2Bb").toString()
            val job = app.downloads.enqueue(DetectedMedia(remote, "test clip", MediaKind.MP4))
            val finished = withTimeout(10_000) { app.downloads.jobs.first { jobs -> jobs.any { it.id == job.id && !it.state.isBusy } } }.first { it.id == job.id }
            assertEquals(finished.errorMessage, DownloadState.COMPLETED, finished.state)
            assertArrayEquals(complete, File(requireNotNull(finished.destPath)).readBytes())
            val requests = List(3) { checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
            assertTrue(requests.all { it.path == "/authorized.mp4?sig=a%2Bb" })
            assertEquals(listOf(null, "bytes=16-", null), requests.map { it.getHeader("Range") })
            assertEquals("\"stable\"", requests[1].getHeader("If-Range"))
        }
    }

    @Test fun transferCooldownSurvivesReloadAndDisallowsEarlyResume() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication() as Video2Application
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "1800"))
            val now = System.currentTimeMillis()
            val job = app.downloads.enqueue(DetectedMedia(server.url("/limited.mp4").toString(), "test clip", MediaKind.MP4))
            val failed = withTimeout(10_000) { app.downloads.jobs.first { jobs -> jobs.any { it.id == job.id && !it.state.isBusy } } }.first { it.id == job.id }
            assertEquals(429, failed.httpStatus)
            assertEquals(server.url("/").host, failed.rateLimitHost)
            assertTrue(failed.retryAtMs!! >= now + 1800_000L)
            app.downloads.resume(job.id) // Synchronizes with persistence and must not start work.
            val reopened = DownloadManager(app, app.library)
            val persisted = reopened.jobs.value.first { it.id == job.id }
            assertEquals(failed.retryAtMs, persisted.retryAtMs)
            assertEquals(failed.rateLimitHost, reopened.retryCooldown(persisted)?.host)
            reopened.resume(job.id)
            assertEquals(DownloadState.FAILED, reopened.jobs.value.first { it.id == job.id }.state)
            assertEquals(1, server.requestCount)
            assertNull(app.library.byId(job.id))
        }
    }

    @Test fun actualPermissionDenialIsNotAutomaticallyRetried() = runBlocking<Unit> {
        val app = RuntimeEnvironment.getApplication() as Video2Application
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val job = app.downloads.enqueue(DetectedMedia(server.url("/denied.mp4").toString(), "test clip", MediaKind.MP4))
            val failed = withTimeout(10_000) { app.downloads.jobs.first { jobs -> jobs.any { it.id == job.id && !it.state.isBusy } } }.first { it.id == job.id }
            assertEquals(DownloadState.FAILED, failed.state)
            assertEquals(MediaProblem.ACCESS, failed.problem)
            assertEquals(403, failed.httpStatus)
            assertFalse(failed.canRetry)
            assertEquals(1, server.requestCount)
            assertNull(app.library.byId(job.id))
        }
    }
}
