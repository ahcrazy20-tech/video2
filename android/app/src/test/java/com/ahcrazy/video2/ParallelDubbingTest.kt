package com.ahcrazy.video2

import com.ahcrazy.video2.core.dubbing.DubFailure
import com.ahcrazy.video2.core.dubbing.DubIssue
import com.ahcrazy.video2.core.dubbing.GeminiTake
import com.ahcrazy.video2.core.net.KeyTester
import com.ahcrazy.video2.data.dubbing.BatchSplitFailure
import com.ahcrazy.video2.data.dubbing.GeminiDubModel
import com.ahcrazy.video2.data.dubbing.GeminiHttpFailure
import com.ahcrazy.video2.data.dubbing.GeminiQuota
import com.ahcrazy.video2.data.dubbing.GeminiQuotaKind
import com.ahcrazy.video2.data.dubbing.GeminiKeyInfo
import com.ahcrazy.video2.data.dubbing.LaneState
import com.ahcrazy.video2.data.dubbing.TtsJob
import com.ahcrazy.video2.data.dubbing.TtsLane
import com.ahcrazy.video2.data.dubbing.TtsProgress
import com.ahcrazy.video2.data.dubbing.TtsScheduler
import com.ahcrazy.video2.data.dubbing.TtsSettings
import com.ahcrazy.video2.data.dubbing.buildTtsLanes
import com.ahcrazy.video2.data.dubbing.sharedProjectGroups
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

/** Lane scheduler: concurrency, per-lane limits, retirement, speaker/model pinning, shared projects. All on a virtual clock. */
class ParallelDubbingTest {
    private val flash = GeminiDubModel.SPEAK
    private val lite = GeminiDubModel.SPEAK_LITE
    private class Clock { var now = 0L }

    private fun jobs(n: Int, voice: (Int) -> String = { "Kore" }) = (1..n).map { TtsJob(it, GeminiTake(voice(it), "line $it", "", "ar-EG")) }

    private fun limit(model: GeminiDubModel, kind: GeminiQuotaKind, wait: Long? = null, projectWide: Boolean = false) =
        GeminiHttpFailure(DubIssue.GEMINI_LIMIT, null, model, 429, GeminiQuota(kind, projectWide, wait, null))

    private fun scheduler(clock: Clock, lanes: List<TtsLane>, settings: TtsSettings = TtsSettings(mixModels = true),
                          parked: MutableList<Pair<TtsLane, Long>> = mutableListOf(), already: Set<TtsLane> = emptySet(),
                          projectOf: (Int) -> String? = { null }) =
        TtsScheduler(lanes, settings, paceMs = 1_000, clock = { clock.now }, wallClock = { clock.now },
            pause = { clock.now += it; yield() }, park = { l, u -> parked += l to u }, parked = { it in already }, projectOf = projectOf)

    private val ok = ByteArray(60)

    /** Real (short) time: lanes only overlap when requests really wait, which a shared fake clock can't show. */
    private fun realScheduler(lanes: List<TtsLane>, pace: Long = 40) =
        TtsScheduler(lanes, TtsSettings(mixModels = true), paceMs = pace)

    @Test fun moreLanesFinishTheSameLinesInLessTime() = runBlocking<Unit> {
        suspend fun elapsed(lanes: List<TtsLane>): Long {
            val start = System.nanoTime()
            val done = java.util.Collections.synchronizedList(mutableListOf<Int>())
            val outcome = realScheduler(lanes).run(jobs(12), { _, _ -> delay(5); ok }, { j, _ -> done += j.number })
            assertEquals((1..12).toSet(), outcome.done)
            assertEquals(12, done.size)
            return (System.nanoTime() - start) / 1_000_000
        }
        val one = elapsed(listOf(TtsLane(0, flash)))
        val four = elapsed(listOf(TtsLane(0, flash), TtsLane(0, lite), TtsLane(1, flash), TtsLane(1, lite)))
        assertTrue("1 lane $one ms vs 4 lanes $four ms", four * 2 <= one)
    }

    @Test fun eachLaneKeepsItsOwnPace() = runBlocking<Unit> {
        val starts = mutableMapOf<TtsLane, MutableList<Long>>()
        val lanes = listOf(TtsLane(0, flash), TtsLane(1, flash))
        realScheduler(lanes).run(jobs(8), { _, lane -> starts.getOrPut(lane) { mutableListOf() } += System.nanoTime() / 1_000_000; ok }, { _, _ -> })
        starts.values.forEach { times -> times.zipWithNext().forEach { (a, b) -> assertTrue("gap ${b - a}", b - a >= 35) } }
        assertEquals(2, starts.size)
    }

    @Test fun aPerMinuteLimitCoolsOnlyThatLaneAndTheLineIsRetried() = runBlocking<Unit> {
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        var first = true
        val used = mutableListOf<TtsLane>()
        val progress = mutableListOf<TtsProgress>()
        val outcome = realScheduler(listOf(a, b)).run(jobs(6), { _, lane ->
            if (lane == a && first) { first = false; throw limit(flash, GeminiQuotaKind.SHORT, 400) }
            used += lane; ok
        }, { _, _ -> }, { progress += it })
        assertEquals((1..6).toSet(), outcome.done)
        assertTrue("other lane carried on: $used", used.count { it == b } >= 4)
        assertTrue(progress.any { p -> p.lanes.any { it.lane == a && it.state == LaneState.COOLING } })
        assertTrue(outcome.failed.isEmpty())
    }

    @Test fun aDailyLimitRetiresTheLaneUntilResetAndTheRestFinishTheWork() = runBlocking<Unit> {
        val clock = Clock()
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        val parked = mutableListOf<Pair<TtsLane, Long>>()
        val aCalls = mutableListOf<Int>()
        val outcome = scheduler(clock, listOf(a, b), parked = parked).run(jobs(6), { j, lane ->
            if (lane == a) { aCalls += j.number; throw limit(flash, GeminiQuotaKind.DAILY) }
            ok
        }, { _, _ -> })
        assertEquals((1..6).toSet(), outcome.done)
        assertEquals(1, aCalls.size) // never asked again
        assertEquals(listOf(a), parked.map { it.first })
        assertTrue(parked.single().second > clock.now)
    }

    @Test fun whenEveryLaneIsSpentTheRemainingLinesAreHandedBackNotThrown() = runBlocking<Unit> {
        val clock = Clock()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash), TtsLane(1, lite))).run(jobs(5), { j, lane ->
            if (j.number <= 2 && lane.key == 0) ok else throw limit(lane.model, GeminiQuotaKind.DAILY)
        }, { _, _ -> })
        assertTrue(outcome.done.size < 5)
        assertEquals(5, outcome.done.size + outcome.leftover.size + outcome.failed.size)
        assertTrue(outcome.leftover.isNotEmpty())
    }

    @Test fun anOverloadedServerMovesTheLineToAnotherLane() = runBlocking<Unit> {
        val clock = Clock()
        val a = TtsLane(0, flash); val b = TtsLane(0, lite)
        val triedOn = mutableMapOf<Int, MutableList<TtsLane>>()
        val outcome = scheduler(clock, listOf(a, b)).run(jobs(4), { j, lane ->
            triedOn.getOrPut(j.number) { mutableListOf() } += lane
            if (lane == a) throw GeminiHttpFailure(DubIssue.GEMINI_SERVICE, null, flash, 503)
            ok
        }, { _, _ -> })
        assertEquals((1..4).toSet(), outcome.done)
        triedOn.values.forEach { assertEquals(b, it.last()) }
    }

    @Test fun aLaneParkedByAnEarlierRunIsProbedAndComesBackWhenItWorks() = runBlocking<Unit> {
        val clock = Clock()
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        val used = mutableSetOf<TtsLane>()
        scheduler(clock, listOf(a, b), already = setOf(a)).run(jobs(4), { _, lane -> used += lane; ok }, { _, _ -> })
        assertEquals(setOf(a, b), used) // the saved stop was a hint: the lane proved itself with a real request
    }

    @Test fun aLaneParkedByAnEarlierRunThatIsReallyExhaustedStaysStoppedAfterOneProbe() = runBlocking<Unit> {
        val clock = Clock()
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        val aCalls = mutableListOf<Int>()
        val outcome = scheduler(clock, listOf(a, b), already = setOf(a)).run(jobs(4), { j, lane ->
            if (lane == a) { aCalls += j.number; throw limit(flash, GeminiQuotaKind.DAILY) }
            ok
        }, { _, _ -> })
        assertEquals((1..4).toSet(), outcome.done)
        assertEquals(1, aCalls.size)
    }

    @Test fun theLaneRemembersWhyItStoppedSoTheScreenCanSayRpmFromDailyFromNoFreeQuota() = runBlocking<Unit> {
        val clock = Clock()
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        val last = mutableListOf<TtsProgress>()
        scheduler(clock, listOf(a, b)).run(jobs(4), { _, lane ->
            if (lane == a) throw GeminiHttpFailure(DubIssue.GEMINI_LIMIT, null, flash, 429,
                GeminiQuota(GeminiQuotaKind.ZERO, false, null, null, "GenerateRequestsPerDayPerProjectPerModel-FreeTier", 0))
            ok
        }, { _, _ -> }, { last += it })
        val error = last.last().lanes.first { it.lane == a }.error!!
        assertEquals(com.ahcrazy.video2.data.dubbing.LaneError.Kind.ZERO, error.kind)
        assertEquals("GenerateRequestsPerDayPerProjectPerModel-FreeTier", error.quotaId)
        assertEquals(0L, error.quotaValue)
    }

    private fun batchOf(vararg numbers: Int): TtsJob {
        val members = numbers.map { n -> TtsJob(n, GeminiTake("Kore", "line $n", "", "ar-EG")) }
        return TtsJob(numbers.first(), GeminiTake("Kore", "batch", "", "ar-EG"), members)
    }

    @Test fun aBatchRequestCountsEveryLineItCoversAsDone() = runBlocking<Unit> {
        val clock = Clock()
        val requests = mutableListOf<Int>()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash))).run(listOf(batchOf(1, 2, 3), batchOf(4, 5)), { j, _ -> requests += j.number; ok }, { _, _ -> })
        assertEquals((1..5).toSet(), outcome.done)
        assertEquals(listOf(1, 4), requests) // two requests for five lines
    }

    @Test fun aBatchThatCannotBeSplitIsAskedAgainAsHalvesAndAPairLineByLine() = runBlocking<Unit> {
        val clock = Clock()
        val requests = mutableListOf<List<Int>>()
        val stored = mutableListOf<Int>()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash), TtsLane(1, flash))).run(listOf(batchOf(1, 2, 3)), { j, _ -> requests += j.numbers; ok },
            { j, _ -> if (j.isBatch) throw BatchSplitFailure(j.members) else stored += j.number })
        assertEquals((1..3).toSet(), outcome.done)
        assertEquals(listOf(1, 2, 3), stored.sorted())
        assertEquals(listOf(1, 2, 3), requests.first())
        // three lines -> a pair and a single; the pair cannot be split either, so its two lines are asked for one by one
        assertEquals(setOf(listOf(1, 2), listOf(3), listOf(1), listOf(2)), requests.drop(1).toSet())
    }

    @Test fun aRejectedBatchCostsTwoRequestsNotOnePerLineWhenTheHalvesAreCutRight() = runBlocking<Unit> {
        val clock = Clock()
        val requests = mutableListOf<List<Int>>()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash))).run(listOf(batchOf(1, 2, 3, 4, 5, 6)), { j, _ -> requests += j.numbers; ok },
            { j, _ -> if (j.isBatch && j.numbers.size > 3) throw BatchSplitFailure(j.members) })
        assertEquals((1..6).toSet(), outcome.done)
        assertEquals(listOf(listOf(1, 2, 3, 4, 5, 6), listOf(1, 2, 3), listOf(4, 5, 6)), requests)
        assertEquals(1, outcome.batchesRejected)
        assertEquals(2, outcome.batchesCut)
    }

    @Test fun afterTwoUnsplittableBatchesTheWaitingBatchesAreTakenApartToo() = runBlocking<Unit> {
        val clock = Clock()
        val batches = mutableListOf<Int>()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash))).run(listOf(batchOf(1, 2), batchOf(3, 4), batchOf(5, 6), batchOf(7, 8)),
            { j, _ -> if (j.isBatch) batches += j.number; ok }, { j, _ -> if (j.isBatch) throw BatchSplitFailure(j.members) })
        assertEquals((1..8).toSet(), outcome.done)
        assertEquals(listOf(1, 3), batches) // the third and fourth batch were never tried as batches
    }

    @Test fun aRequestThatNeverAnswersIsMovedToAnotherLaneInsteadOfHangingTheRun() = runBlocking<Unit> {
        val a = TtsLane(0, flash); val b = TtsLane(1, flash)
        val outcome = TtsScheduler(listOf(a, b), TtsSettings(mixModels = true), paceMs = 10, synthTimeoutMs = 150)
            .run(jobs(4), { _, lane -> if (lane == a) delay(60_000) else delay(5); ok }, { _, _ -> })
        assertEquals((1..4).toSet(), outcome.done)
    }

    @Test fun oneModelPerSpeakerKeepsEachSpeakersLinesOnOneModel() = runBlocking<Unit> {
        val clock = Clock()
        val lanes = listOf(TtsLane(0, flash), TtsLane(0, lite), TtsLane(1, flash), TtsLane(1, lite))
        val modelsBySpeaker = mutableMapOf<String, MutableSet<GeminiDubModel>>()
        val outcome = scheduler(clock, lanes, TtsSettings(mixModels = false)).run(jobs(10) { if (it % 2 == 0) "Kore" else "Puck" },
            { j, lane -> modelsBySpeaker.getOrPut(j.take.voice) { mutableSetOf() } += lane.model; ok }, { _, _ -> })
        assertEquals((1..10).toSet(), outcome.done)
        modelsBySpeaker.values.forEach { assertEquals(1, it.size) }
        assertEquals(2, modelsBySpeaker.values.flatten().toSet().size) // the two speakers use different models
    }

    @Test fun mixingModelsLetsOneSpeakerUseEveryLane() = runBlocking<Unit> {
        val clock = Clock()
        val lanes = listOf(TtsLane(0, flash), TtsLane(0, lite))
        val models = mutableSetOf<GeminiDubModel>()
        scheduler(clock, lanes, TtsSettings(mixModels = true)).run(jobs(8), { _, lane -> models += lane.model; ok }, { _, _ -> })
        assertEquals(setOf(flash, lite), models)
    }

    @Test fun ifAModelDiesItsSpeakersMoveToTheOtherModelAndAreCounted() = runBlocking<Unit> {
        val clock = Clock()
        val lanes = listOf(TtsLane(0, flash), TtsLane(0, lite))
        var last: TtsProgress? = null
        val outcome = scheduler(clock, lanes, TtsSettings(mixModels = false)).run(jobs(6) { if (it % 2 == 0) "Kore" else "Puck" },
            { _, lane -> if (lane.model == lite) throw GeminiHttpFailure(DubIssue.GEMINI_MODEL, null, lite, 404) else ok },
            { _, _ -> }, { last = it })
        assertEquals((1..6).toSet(), outcome.done)
        assertTrue(last!!.otherModelLines > 0)
    }

    @Test fun aModelThatAnswers400IsRetiredAndItsLinesStillGetVoicedByAnotherModel() = runBlocking<Unit> {
        val clock = Clock()
        val rejecting = GeminiDubModel.SPEAK_31
        val lanes = listOf(TtsLane(0, flash), TtsLane(0, rejecting), TtsLane(1, rejecting))
        val outcome = scheduler(clock, lanes, TtsSettings(models = listOf(flash, rejecting), mixModels = true)).run(jobs(8),
            { _, lane -> if (lane.model == rejecting) throw GeminiHttpFailure(DubIssue.GEMINI_SERVICE, null, rejecting, 400) else ok },
            { _, _ -> })
        assertEquals((1..8).toSet(), outcome.done)
        assertTrue(outcome.failed.isEmpty())
    }

    @Test fun aNonQuotaFailureOnlyFailsThatLine() = runBlocking<Unit> {
        val clock = Clock()
        val outcome = scheduler(clock, listOf(TtsLane(0, flash), TtsLane(1, flash))).run(jobs(4), { j, _ ->
            if (j.number == 2) throw DubFailure(DubIssue.SYNTHESIS, 2) else ok
        }, { _, _ -> })
        assertEquals(setOf(1, 3, 4), outcome.done)
        assertEquals(setOf(2), outcome.failed.keys)
    }

    // ---- shared Google projects ----

    @Test fun keysFromOneProjectGetOneLanePerModel() {
        val project = { k: Int -> if (k < 2) "111" else "222" }
        val lanes = buildTtsLanes(4, TtsSettings(models = listOf(flash, lite), maxLanes = 10), project)
        assertEquals(listOf(TtsLane(0, flash), TtsLane(0, lite), TtsLane(2, flash), TtsLane(2, lite)), lanes)
        assertEquals(8, buildTtsLanes(4, TtsSettings(models = listOf(flash, lite), maxLanes = 10)).size)
        assertEquals(8, buildTtsLanes(4, TtsSettings(maxLanes = 20)).size)
        assertEquals(3, buildTtsLanes(4, TtsSettings(maxLanes = 3)).size)
        assertEquals(listOf(TtsLane(0, lite)), buildTtsLanes(1, TtsSettings(models = listOf(lite))))
    }

    @Test fun aDailyLimitRetiresLanesOfTheSameProjectAndModelOnly() = runBlocking<Unit> {
        val clock = Clock()
        val lanes = listOf(TtsLane(0, flash), TtsLane(1, flash), TtsLane(0, lite), TtsLane(2, flash))
        val parked = mutableListOf<Pair<TtsLane, Long>>()
        scheduler(clock, lanes, parked = parked, projectOf = { if (it < 2) "111" else "222" }).run(jobs(6), { _, lane ->
            if (lane == TtsLane(0, flash)) throw limit(flash, GeminiQuotaKind.DAILY) else ok
        }, { _, _ -> })
        assertEquals(setOf(TtsLane(0, flash), TtsLane(1, flash)), parked.map { it.first }.toSet())
    }

    @Test fun keysWithTheSameProjectNumberAreGroupedForTheWarning() {
        val infos = listOf(GeminiKeyInfo("gemini", "Account A", "111"), GeminiKeyInfo("gemini2", "", "111"),
            GeminiKeyInfo("gemini3", "B", "222"), GeminiKeyInfo("gemini4", "", null), GeminiKeyInfo("gemini5", "", null))
        val groups = sharedProjectGroups(infos)
        assertEquals(1, groups.size)
        assertEquals(listOf("gemini", "gemini2"), groups.single().map { it.slot })
    }

    @Test fun theProjectNumberIsReadFromGoogleErrorMetadataAndNothingElse() {
        val body = """{"error":{"code":403,"message":"YouTube Data API v3 has not been used in project 123456789012 before or it is disabled.",
            "details":[{"@type":"type.googleapis.com/google.rpc.ErrorInfo","reason":"SERVICE_DISABLED",
            "metadata":{"consumer":"projects/123456789012","containerInfo":"123456789012","service":"youtube.googleapis.com"}}]}}"""
        assertEquals("123456789012", KeyTester.parseGoogleProjectNumber(body))
        assertEquals("98765432", KeyTester.parseGoogleProjectNumber("""{"error":{"message":"blocked for project 98765432."}}"""))
        assertNull(KeyTester.parseGoogleProjectNumber("""{"error":{"code":400,"message":"API key not valid"}}"""))
        assertNull(KeyTester.parseGoogleProjectNumber(""))
    }

    @Test fun pinnedVoiceCanRetryAfterItsOnlyCompatibleLaneFails() = runBlocking<Unit> {
        val lanes = listOf(TtsLane(0, flash), TtsLane(0, lite))
        val used = mutableListOf<TtsLane>()
        val outcome = kotlinx.coroutines.withTimeout(3000L) {
            scheduler(Clock(), lanes, TtsSettings(mixModels = false)).run(jobs(1), { j, lane ->
                used += lane
                if (used.size == 1) throw DubFailure(DubIssue.GEMINI_NETWORK, j.number)
                ok
            }, { _, _ -> })
        }
        assertEquals(setOf(1), outcome.done)
        assertEquals(2, used.size)
        assertEquals(used.first(), used.last())
    }

    @Test fun retryRoundDoesNotCountOldSuccessesOrFailures() = runBlocking<Unit> {
        val scheduler = scheduler(Clock(), listOf(TtsLane(0, flash)))
        scheduler.run(jobs(2), { j, _ -> if (j.number == 2) throw DubFailure(DubIssue.SYNTHESIS, 2) else ok }, { _, _ -> })
        val retry = scheduler.run(jobs(2).takeLast(1), { _, _ -> ok }, { _, _ -> }, {
            assertTrue(it.done <= it.total)
        })
        assertEquals(setOf(2), retry.done)
        assertTrue(retry.failed.isEmpty())
    }
}
