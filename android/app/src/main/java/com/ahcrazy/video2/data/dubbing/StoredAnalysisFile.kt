package com.ahcrazy.video2.data.dubbing

import android.util.AtomicFile
import com.ahcrazy.video2.core.dubbing.GeminiReaction
import com.ahcrazy.video2.core.dubbing.GeminiRegister
import com.ahcrazy.video2.core.dubbing.GeminiTone
import com.ahcrazy.video2.core.dubbing.StoredCue
import com.ahcrazy.video2.core.model.SubCue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The dubbing notes of a transcription, saved as analysis.json beside the subtitle files. */
internal object StoredAnalysisFile {
    const val NAME = "analysis.json"

    fun forSubtitle(srt: File) = File(srt.parentFile, NAME)

    /** Writes the notes of every cue that has a speaker; nothing is written when no cue has any. */
    fun write(file: File, cues: List<SubCue>) {
        val noted = cues.filter { it.speaker.isNotBlank() }
        if (noted.isEmpty()) return
        val array = JSONArray()
        noted.forEach { c ->
            array.put(JSONObject().put("s", c.startSec).put("e", c.endSec).put("sp", c.speaker)
                .put("vo", c.voice).put("to", c.tone).put("re", c.reaction))
        }
        val atomic = AtomicFile(file)
        val out = atomic.startWrite()
        try { out.write(array.toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(out) }
        catch (e: Exception) { atomic.failWrite(out); throw e }
    }

    fun fromCues(cues: List<SubCue>): List<StoredCue> = cues.filter { it.speaker.isNotBlank() }.map { c ->
        StoredCue(c.startSec, c.endSec, c.speaker,
            when (c.voice) { "male" -> GeminiRegister.MASCULINE; "female" -> GeminiRegister.FEMININE; else -> GeminiRegister.UNKNOWN },
            GeminiTone.entries.firstOrNull { it.name.equals(c.tone, true) } ?: GeminiTone.NATURAL,
            GeminiReaction.entries.firstOrNull { it.name.equals(c.reaction, true) },
            fromText = c.speaker.startsWith("t:"))
    }

    fun read(file: File): List<StoredCue> = runCatching {
        if (!file.isFile) return emptyList()
        val array = JSONArray(file.readText(Charsets.UTF_8))
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val speaker = o.optString("sp")
            if (speaker.isBlank() || !o.has("s") || !o.has("e")) return@mapNotNull null
            StoredCue(o.optDouble("s"), o.optDouble("e"), speaker,
                when (o.optString("vo")) { "male" -> GeminiRegister.MASCULINE; "female" -> GeminiRegister.FEMININE; else -> GeminiRegister.UNKNOWN },
                GeminiTone.entries.firstOrNull { it.name.equals(o.optString("to"), true) } ?: GeminiTone.NATURAL,
                GeminiReaction.entries.firstOrNull { it.name.equals(o.optString("re"), true) },
                fromText = speaker.startsWith("t:"))
        }
    }.getOrDefault(emptyList())
}
