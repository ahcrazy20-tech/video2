package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.KeyStatus
import com.ahcrazy.video2.core.net.KeyTestResult
import com.ahcrazy.video2.core.net.KeyTester
import com.ahcrazy.video2.data.KeyDoctor
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The daily key check: what it reports, what it flags, and that it asks providers for lists only (no text requests). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Video2Application::class)
class KeyDoctorTest {
    private val keys = mapOf(
        "groq" to listOf("gsk_aaaa1111"), "cerebras" to listOf("csk_bbbb2222", "csk_cccc3333"),
        "gemini" to listOf("AIza-main-0001"), "gemini2" to listOf("AIza-two-0002"), "gemini3" to listOf("AIza-three-0003"),
        "gemini4" to listOf("AIza-four-0004"), "azure" to listOf("azure-key-9999"))
    private val project = mapOf("AIza-main-0001" to "111111", "AIza-two-0002" to "222222", "AIza-three-0003" to "222222", "AIza-four-0004" to "222222")

    private fun quick(provider: String, key: String): KeyTestResult = when {
        provider == "azure" -> KeyTestResult(KeyStatus.UNSUPPORTED)
        key == "csk_cccc3333" -> KeyTestResult(KeyStatus.RATE_LIMITED)
        key == "AIza-four-0004" -> KeyTestResult(KeyStatus.INVALID, detail = "HTTP 400")
        key.startsWith("AIza") -> KeyTestResult(KeyStatus.VALID, listOf("m1", "m2"), project = project[key])
        else -> KeyTestResult(KeyStatus.VALID, listOf("m1"))
    }

    private fun report(): KeyDoctor.Report {
        var ticks = 0L
        return KeyDoctor.check(KeyDoctor.providers(), { keys[it].orEmpty() }, ::quick, now = { 5_000L }, clock = { ticks += 40_000_000L; ticks })
    }

    @Test fun everyKeyIsCheckedWithItsOwnTimeAndProvidersThatCannotBeCheckedAreLeftOut() {
        val r = report()
        assertEquals(5_000L, r.at)
        assertEquals(7, r.entries.size) // 8 saved keys, azure cannot be checked from here
        assertTrue(r.entries.none { it.provider == "azure" })
        val second = r.entries.single { it.provider == "cerebras" && it.slot == 2 }
        assertEquals("3333", second.tail)
        assertEquals(KeyStatus.RATE_LIMITED, second.status)
        assertTrue(r.entries.all { it.ms == 40L })
        assertTrue(r.entries.none { it.tail.length > 4 })
    }

    @Test fun aRejectedKeyAndGeminiKeysOfOneProjectAreFlagged() {
        val found = KeyDoctor.findings(report())
        assertEquals(listOf(KeyDoctor.Kind.REJECTED, KeyDoctor.Kind.SAME_PROJECT), found.map { it.kind })
        val rejected = found[0]
        assertEquals("gemini4", rejected.provider); assertEquals("0004", rejected.tail)
        // gemini2 and gemini3 are one project: the second one is the finding, pointing at the first; the rejected key is not counted twice.
        val same = found[1]
        assertEquals("gemini3", same.provider); assertEquals("gemini2", same.other)
        val text = KeyDoctor.describe(same, ar = true)
        assertTrue(text, text.contains("0003") && !text.contains("AIza-three"))
    }

    @Test fun theSummaryCountsEachKindOfAnswer() {
        val c = KeyDoctor.counts(report())
        assertEquals(KeyDoctor.Counts(working = 5, resting = 1, rejected = 1, unclear = 0), c)
        assertEquals("5 working · 1 resting · 1 rejected · 0 unclear (offline?)", KeyDoctor.summaryLine(report(), ar = false))
    }

    @Test fun theReportSurvivesBeingSavedAndOnlyKeepsTheTail() {
        val json = KeyDoctor.toJson(report())
        assertFalse(json, json.contains("gsk_") || json.contains("AIza"))
        assertEquals(report(), KeyDoctor.fromJson(json))
        assertNull(KeyDoctor.fromJson("not json"))
    }

    @Test fun theKeyListHasWorkersAiAndEveryGeminiSlotOnce() {
        val p = KeyDoctor.providers()
        assertEquals(p.size, p.toSet().size)
        assertTrue("cloudflare" in p && "gemini" in p && "gemini10" in p && "groq" in p)
    }

    @Test fun theQuickCheckAsksForListsOnlyAndReadsTheGoogleProject() {
        val calls = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            calls += req.method + " " + req.url.host + req.url.encodedPath
            val (code, body) = when {
                req.url.host.contains("youtube") -> 403 to """{"error":{"details":[{"metadata":{"consumer":"projects/123456789"}}]}}"""
                req.url.encodedPath.endsWith("/models") -> 200 to """{"data":[{"id":"openai/gpt-oss-120b"},{"id":"other"}]}"""
                else -> 500 to "unexpected"
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }).build()
        val tester = KeyTester(http)
        val groq = tester.quick("groq", "gsk_aaaa1111")
        assertEquals(KeyStatus.VALID, groq.status)
        assertEquals(listOf("openai/gpt-oss-120b"), groq.models)
        val gemini = tester.quick("gemini2", "AIza-two-0002")
        assertEquals(KeyStatus.VALID, gemini.status)
        assertEquals("123456789", gemini.project)
        assertTrue(calls.toString(), calls.all { it.startsWith("GET ") })
    }
}
