package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.core.util.SceneReviewProposal
import com.ahcrazy.video2.core.util.SceneReviewRules
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SceneReviewProposalTest {
    private val good = SubCue(0, 0.0, 1.0, "Good morning", "صباح الخير")
    private val wrong = SubCue(1, 1.2, 3.0, "The pump has 12 valves", "المضخة بها 13 صمام", speaker = "A")
    private val missing = SubCue(2, 10.0, 12.0, "We are ready", "")
    private val cues = listOf(good, wrong, missing)

    @Test fun requestContainsOnlySelectedLinesAndReadOnlyNearbyContext() {
        val req = SceneReviewProposal.request(cues, "ar", "Arabic", "Egyptian", emptyList())!!
        assertEquals(listOf(1, 2), req.positions)
        assertTrue(req.user.contains("Previous source (context only): Good morning"))
        assertFalse(req.user.contains("Next source (context only): We are ready"))
        assertTrue(req.user.contains("Known speaker label: A"))
        assertTrue(req.system.contains("Egyptian"))
        assertEquals("", cues[2].translated)
    }

    @Test fun strictAlignmentAndNumberSafetyThenExplicitApplication() {
        val req = SceneReviewProposal.request(cues, "ar", "Arabic", "Egyptian", emptyList())!!
        assertTrue(SceneReviewProposal.changes(cues, req, "1. المضخة فيها 12 صمام").isEmpty())
        assertTrue(SceneReviewProposal.changes(cues, req, "1. المضخة فيها 12 صمام\n1. إحنا جاهزين").isEmpty())
        val rejected = SceneReviewProposal.changes(cues, req, "1. المضخة فيها 14 صمام\n2. إحنا جاهزين")
        assertEquals(listOf(2), rejected.map { it.position })
        val proposals = SceneReviewProposal.changes(cues, req, "1. المضخة فيها 12 صمام\n2. إحنا جاهزين")
        assertEquals(listOf(1, 2), proposals.map { it.position })
        assertEquals(wrong, cues[1])
        val accepted = SceneReviewProposal.apply(cues, listOf(proposals.first()))
        assertEquals(wrong.copy(translated = "المضخة فيها 12 صمام"), accepted[1])
        assertEquals(missing, accepted[2])
        assertEquals(cues, SceneReviewProposal.apply(cues, emptyList()))
        val edited = cues.toMutableList().apply { this[1] = wrong.copy(translated = "تصحيح يدوي") }
        assertEquals(edited, SceneReviewProposal.apply(edited, listOf(proposals.first())))
    }

    @Test fun formalRegisterIsFlaggedOnlyWhenEgyptianIsSelected() {
        val cue = SubCue(0, 0.0, 5.0, "What will we do now?", "ماذا سوف نفعل الآن؟")
        assertTrue(SceneReviewRules.inspect(listOf(cue), "ar").selected.isEmpty())
        val report = SceneReviewRules.inspect(listOf(cue), "ar", egyptian = true)
        assertTrue(SceneReviewRules.Reason.DIALECT_REGISTER in report.selected.single().reasons)
        assertEquals("ماذا سوف نفعل الآن؟", cue.translated)
    }

    @Test fun unknownLabelIsNotSentAsSpeakerIdentity() {
        val cue = wrong.copy(speaker = "unknown")
        val request = SceneReviewProposal.request(listOf(cue), "ar", "Arabic", "Egyptian", emptyList())!!
        assertFalse(request.user.contains("Known speaker label"))
    }

    @Test fun noProviderCallWithoutExplicitConsentAndNoAutomaticSave() = runBlocking {
        val req = SceneReviewProposal.request(cues, "ar", "Arabic", "Egyptian", emptyList())!!
        var calls = 0
        val ask: suspend (String, String) -> String? = { _, _ -> calls++; "1. المضخة فيها 12 صمام\n2. إحنا جاهزين" }
        assertTrue(SceneReviewProposal.review(cues, req, false, ask).isEmpty())
        assertTrue(SceneReviewProposal.review(cues, null, true, ask).isEmpty())
        assertEquals(0, calls)
        val proposed = SceneReviewProposal.review(cues, req, true, ask)
        assertEquals(1, calls)
        assertEquals(2, proposed.size)
        assertEquals(wrong, cues[1])
        assertEquals(missing, cues[2])
    }
}
