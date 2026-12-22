package com.ahcrazy.video2.data.dubbing

import android.content.Context
import com.ahcrazy.video2.data.KeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal data class SupertonicDownloadState(val running: Boolean = false, val done: Long = 0, val error: String? = null)

/** The voices download, kept alive in the background and independent of the settings screen. */
internal object SupertonicDownload {
    val state = MutableStateFlow(SupertonicDownloadState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Synchronized fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        state.value = SupertonicDownloadState(running = true)
        KeepAlive.acquire(app, "offline-voices", "بننزّل أصوات الدبلجة")
        job = scope.launch {
            try {
                SupertonicModel.download(app, stop = { ensureActive() }) { done -> state.value = SupertonicDownloadState(true, done) }
                state.value = SupertonicDownloadState()
            } catch (e: CancellationException) { state.value = SupertonicDownloadState(); throw e }
            catch (e: Exception) { state.value = SupertonicDownloadState(error = e.message ?: e.javaClass.simpleName) }
            finally { KeepAlive.release(app, "offline-voices") }
        }
    }

    @Synchronized fun cancel() { job?.cancel() }
}
