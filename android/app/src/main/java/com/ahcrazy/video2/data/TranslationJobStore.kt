package com.ahcrazy.video2.data

import com.ahcrazy.video2.core.model.OfflinePreset
import com.ahcrazy.video2.core.model.TranslationJob
import com.ahcrazy.video2.core.model.TranslationMode
import com.ahcrazy.video2.core.model.TranslationPhase
import com.ahcrazy.video2.data.offline.atomicText
import com.ahcrazy.video2.data.offline.hasCheckpoint
import com.ahcrazy.video2.data.offline.readCheckpoint
import com.ahcrazy.video2.data.offline.readOfflinePerformance
import com.ahcrazy.video2.data.offline.toJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Owns the on-disk job format. No engine or UI dependencies; keep old jobs.json fields compatible. */
internal class TranslationJobStore(private val file: File) {
    fun save(jobs: List<TranslationJob>) {
        val arr = JSONArray()
        jobs.forEach { j -> arr.put(JSONObject().apply {
            put("id", j.id); put("videoId", j.videoId); put("videoTitle", j.videoTitle)
            put("sourceLang", j.sourceLang); put("targetLang", j.targetLang)
            put("stt", j.sttProvider); put("refiner", j.refinerProvider); put("translator", j.translatorProvider)
            put("phase", j.phase.name); put("progress", j.progress); put("cueCount", j.cueCount)
            put("createdAt", j.createdAt); put("message", j.message ?: JSONObject.NULL)
            put("mode", j.mode.name); put("offlineModel", j.offlineModel ?: JSONObject.NULL)
            put("offlineIssue", j.offlineIssue ?: JSONObject.NULL)
            put("offlineSpeechModel", j.offlineSpeechModel ?: JSONObject.NULL)
            put("offlineFastSpeech", j.offlineFastSpeech)
            put("offlineSilenceGate", j.offlineSilenceGate)
            put("arabicStyle", j.arabicStyle)
            put("offlineTranscriptFrom", j.offlineTranscriptFrom ?: JSONObject.NULL)
            put("offlinePreset", j.offlinePreset.name)
            put("offlinePerformance", j.offlinePerformance?.toJson() ?: JSONObject.NULL)
        }) }
        atomicText(file, arr.toString())
    }

    fun load(): List<TranslationJob> {
        if (!hasCheckpoint(file)) return emptyList()
        val arr = JSONArray(readCheckpoint(file))
        // One malformed entry must not hide every previous job. Keep the first entry for a duplicate id.
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { decode(arr.getJSONObject(i)) }.onFailure {
                DiagLog.log("translate", "skipping unreadable saved job at index $i")
            }.getOrNull()
        }.distinctBy { it.id }
    }

    private fun decode(o: JSONObject): TranslationJob =
                TranslationJob(o.getString("id"), o.getString("videoId"), o.getString("videoTitle"),
                    o.optString("sourceLang", "auto"), o.optString("targetLang", "ar"),
                    o.optString("stt", "auto"), o.optString("refiner", "auto"), o.optString("translator", "auto"),
                    runCatching { TranslationPhase.valueOf(o.optString("phase")) }.getOrDefault(TranslationPhase.QUEUED),
                    o.optDouble("progress", 0.0).takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0, o.optInt("cueCount"),
                    o.optString("message").takeIf { !o.isNull("message") && it.isNotBlank() }, o.optLong("createdAt"),
                    mode = TranslationMode.fromStored(if (o.has("mode")) o.optString("mode", "unknown") else null),
                    offlineModel = o.optString("offlineModel", "").takeIf { !o.isNull("offlineModel") && it.isNotBlank() },
                    offlineIssue = o.optString("offlineIssue", "").takeIf { !o.isNull("offlineIssue") && it.isNotBlank() },
                    offlineSpeechModel = o.optString("offlineSpeechModel", "").takeUnless { o.isNull("offlineSpeechModel") },
                    offlineFastSpeech = o.optBoolean("offlineFastSpeech"),
                    offlineTranscriptFrom = o.optString("offlineTranscriptFrom").takeUnless { o.isNull("offlineTranscriptFrom") },
                    offlinePreset = OfflinePreset.fromStored(o.optString("offlinePreset")),
                    offlinePerformance = readOfflinePerformance(o.optJSONObject("offlinePerformance")),
                    offlineSilenceGate = o.optBoolean("offlineSilenceGate"),
                    arabicStyle = o.optString("arabicStyle", "msa"))
}
