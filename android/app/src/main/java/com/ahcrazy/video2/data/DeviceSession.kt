package com.ahcrazy.video2.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal data class DeviceReading(val seconds: Long, val pssMb: Long, val cpu: Int, val battery: Int?, val temp: Float?, val thermal: Int?)
internal data class SessionSummary(val running: Boolean = false, val latest: DeviceReading? = null,
    val peakMb: Long = 0, val firstBattery: Int? = null, val samples: Int = 0, val error: Boolean = false)

internal object DeviceSession {
    val state = MutableStateFlow(SessionSummary())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    @Synchronized fun stop() { worker?.cancel() }

    @Synchronized fun start(context: Context) {
        if (worker?.isCompleted == false) return
        val app = context.applicationContext
        state.value = SessionSummary(running = true)
        worker = scope.launch {
            val start = SystemClock.elapsedRealtime()
            var last = start
            var cpu = android.os.Process.getElapsedCpuTime()
            try {
                while (isActive) {
                    delay(5000)
                    val now = SystemClock.elapsedRealtime()
                    val used = android.os.Process.getElapsedCpuTime()
                    val power = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                    val level = power?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                    val scale = power?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                    val battery = if (level >= 0 && scale > 0) level * 100 / scale else null
                    val temp = power?.takeIf { it.hasExtra(BatteryManager.EXTRA_TEMPERATURE) }
                        ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.div(10f)
                    val thermal = if (Build.VERSION.SDK_INT >= 29) app.getSystemService(PowerManager::class.java).currentThermalStatus else null
                    val sample = DeviceReading((now - start) / 1000, Debug.getPss() / 1024,
                        ((used - cpu) * 100 / (now - last).coerceAtLeast(1)).toInt(), battery, temp, thermal)
                    val old = state.value
                    state.value = SessionSummary(true, sample, maxOf(old.peakMb, sample.pssMb), old.firstBattery ?: battery, old.samples + 1)
                    if (old.samples % 6 == 0) DiagLog.log("perf", "screen=${PerfTrace.currentScreen} $sample")
                    last = now
                    cpu = used
                    if (sample.seconds >= 900) break
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { state.value = state.value.copy(error = true) }
            finally {
                state.value = state.value.copy(running = false)
                DiagLog.log("perf", "session ${state.value}")
            }
        }
    }
}
