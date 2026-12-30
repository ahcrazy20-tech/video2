package com.ahcrazy.video2

import com.ahcrazy.video2.core.model.*
import com.ahcrazy.video2.data.TranslationJobStore
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TranslationJobStoreTest {
    @Test fun roundTripAndOldRecordsSurviveOneCorruptEntry() {
        val dir = createTempDir()
        try {
            val file = File(dir, "jobs.json")
            val store = TranslationJobStore(file)
            val cloud = TranslationJob("a", "vid", "Title", phase = TranslationPhase.TRANSLATING, progress = .8,
                arabicStyle = "egyptian", message = "working")
            val local = cloud.copy(id = "b", mode = TranslationMode.ON_DEVICE, offlineSpeechModel = "speech", offlineFastSpeech = true)
            store.save(listOf(cloud, local))
            assertEquals(listOf(cloud, local), store.load())
            val arr = JSONArray(file.readText())
            arr.put("broken record")
            arr.put(arr.getJSONObject(0))
            arr.put(org.json.JSONObject().put("id", "old").put("videoId", "vid").put("videoTitle", "Old"))
            file.writeText(arr.toString())
            val loaded = store.load()
            assertEquals(listOf("a", "b", "old"), loaded.map { it.id })
            assertEquals(TranslationMode.CLOUD, loaded.last().mode)
            assertEquals(TranslationPhase.QUEUED, loaded.last().phase)
        } finally { dir.deleteRecursively() }
    }
}
