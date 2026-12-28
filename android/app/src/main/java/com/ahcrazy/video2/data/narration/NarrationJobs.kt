package com.ahcrazy.video2.data.narration

import android.content.Context
import com.ahcrazy.video2.Video2Application
import com.ahcrazy.video2.core.model.SavedVideo
import com.ahcrazy.video2.core.model.SubCue
import com.ahcrazy.video2.data.DiagLog
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** What the narrator track of one video is doing right now. */
sealed interface NarrationState {
    data object Idle : NarrationState
    data class Building(val done: Int, val total: Int, val stage: String) : NarrationState
    data class Failed(val message: String) : NarrationState
}

/** The narrator tracks being built (one per video, in the app's own scope so leaving the player does not stop them). */
object NarrationJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val _states = MutableStateFlow<Map<String, NarrationState>>(emptyMap())
    val states: StateFlow<Map<String, NarrationState>> = _states.asStateFlow()

    fun isRunning(videoId: String): Boolean = jobs[videoId]?.isActive == true

    fun start(context: Context, video: SavedVideo, cues: List<SubCue>) {
        val app = context.applicationContext as? Video2Application ?: return
        if (isRunning(video.id)) return
        val key = "narration:${video.id}"
        KeepAlive.acquire(app, key, "جارٍ تجهيز الراوي لـ «${video.title}»")
        _states.update { it + (video.id to NarrationState.Building(0, 1, "بجهّز")) }
        jobs[video.id] = scope.launch {
            try {
                NarrationBuilder.build(app, video, cues) { done, total, stage ->
                    _states.update { it + (video.id to NarrationState.Building(done, total, stage)) }
                }
                _states.update { it - video.id }
            } catch (e: CancellationException) {
                _states.update { it - video.id }
                throw e
            } catch (e: NarrationFailure) {
                _states.update { it + (video.id to NarrationState.Failed(e.message.orEmpty())) }
            } catch (e: Exception) {
                DiagLog.log("narration", "narrator track of ${video.id.take(8)} failed", e)
                _states.update { it + (video.id to NarrationState.Failed(e.message ?: e.javaClass.simpleName)) }
            } finally {
                KeepAlive.release(app, key)
                jobs.remove(video.id)
            }
        }
    }

    fun cancel(videoId: String) { jobs[videoId]?.cancel() }

    fun clearFailure(videoId: String) { _states.update { if (it[videoId] is NarrationState.Failed) it - videoId else it } }
}
