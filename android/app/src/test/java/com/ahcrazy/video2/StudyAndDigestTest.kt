package com.ahcrazy.video2

import com.ahcrazy.video2.data.StudyPack
import com.ahcrazy.video2.data.VideoDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StudyAndDigestTest {
    @Test fun readsADigestWrappedInText() {
        val reply = "Sure!\n```json\n{\"summary\": \"سطر ١\\nسطر ٢\\nسطر ٣\\nسطر ٤\", \"tags\": [\"#تعليم\", \"فيزياء\", \"فيزياء\", \"\", \"العربية\"]}\n```"
        val digest = VideoDigest.parse(reply)
        assertNotNull(digest)
        assertEquals("سطر ١\nسطر ٢\nسطر ٣", digest!!.summary)
        assertEquals(listOf("تعليم", "فيزياء", "العربية"), digest.tags)
        assertTrue(digest.matches("فيزياء"))
    }

    @Test fun rejectsAnEmptyDigest() {
        assertNull(VideoDigest.parse("no json here"))
        assertNull(VideoDigest.parse("{\"summary\": \"\", \"tags\": []}"))
    }

    @Test fun readsTimesInSeveralForms() {
        assertEquals(754.0, StudyPack.seconds("[12:34]")!!, 0.0)
        assertEquals(3723.0, StudyPack.seconds("1:02:03")!!, 0.0)
        assertNull(StudyPack.seconds("soon"))
    }

    @Test fun mergesStudyReplies() {
        val one = "{\"notes\": [{\"t\": \"02:00\", \"text\": \"ب\"}], \"cards\": [{\"t\": \"02:10\", \"q\": \"س؟\", \"a\": \"ج\"}]}"
        val two = "```{\"notes\": [{\"t\": \"00:30\", \"text\": \"أ\"}, {\"t\": \"x\", \"text\": \"ج\"}], \"cards\": [{\"q\": \"\", \"a\": \"x\"}]}```"
        val pack = StudyPack.parse(listOf(one, two))
        assertEquals(listOf("أ", "ب", "ج"), pack.notes.map { it.text })
        assertEquals(30.0, pack.notes.first().timeSec!!, 0.0)
        assertNull(pack.notes.last().timeSec)
        assertEquals(1, pack.cards.size)
        assertEquals(StudyPack.fromJson(pack.toJson()), pack)
    }
}
