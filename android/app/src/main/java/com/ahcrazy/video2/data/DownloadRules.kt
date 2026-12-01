package com.ahcrazy.video2.data

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.ahcrazy.video2.core.model.DownloadJob
import com.ahcrazy.video2.core.model.DownloadState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Calendar

/** Why a queued download is not started yet. */
enum class WaitReason { SCHEDULE, CHARGING, WIFI, BATTERY }

/** What the phone looks like right now. */
data class DeviceState(val onWifi: Boolean, val batteryPercent: Int, val charging: Boolean, val nowMs: Long)

/** Global switches from the Downloads screen. */
data class RuleSet(val wifiOnly: Boolean = false, val minBatteryPercent: Int = 0)

/** Per download: «ابدأ الساعة 2 بالليل وأنا شاحن». */
data class JobPlan(val startAtMs: Long = 0L, val needsCharging: Boolean = false) {
    val isDefault: Boolean get() = startAtMs <= 0L && !needsCharging
}

/** The decision itself, free of Android so it can be unit-tested. */
fun waitReason(rules: RuleSet, plan: JobPlan, device: DeviceState): WaitReason? = when {
    plan.startAtMs > device.nowMs -> WaitReason.SCHEDULE
    plan.needsCharging && !device.charging -> WaitReason.CHARGING
    rules.wifiOnly && !device.onWifi -> WaitReason.WIFI
    rules.minBatteryPercent > 0 && !device.charging && device.batteryPercent < rules.minBatteryPercent -> WaitReason.BATTERY
    else -> null
}

/** The next time the clock shows [hour]:00 (today if it has not passed yet, otherwise tomorrow). */
fun nextOccurrenceOfHour(hour: Int, nowMs: Long): Long {
    val c = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23)); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    if (c.timeInMillis <= nowMs) c.add(Calendar.DAY_OF_MONTH, 1)
    return c.timeInMillis
}

/**
 * Queue order and start rules in front of the download engine. A queued job waits here (without taking a
 * download slot) until its turn and the rules allow it. Transfers already running are not interrupted.
 */
class DownloadRules internal constructor(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("download-rules", Context.MODE_PRIVATE)
    private val _rules = MutableStateFlow(RuleSet(prefs.getBoolean("wifiOnly", false), prefs.getInt("minBattery", 0)))
    val rules: StateFlow<RuleSet> = _rules
    private val _waiting = MutableStateFlow<Map<String, WaitReason>>(emptyMap())
    /** Queued jobs that are held back, and why. */
    val waiting: StateFlow<Map<String, WaitReason>> = _waiting
    private var armed: JobPlan? = null

    fun setWifiOnly(on: Boolean) { prefs.edit().putBoolean("wifiOnly", on).apply(); _rules.value = _rules.value.copy(wifiOnly = on) }
    fun setMinBattery(percent: Int) { prefs.edit().putInt("minBattery", percent).apply(); _rules.value = _rules.value.copy(minBatteryPercent = percent) }

    /** Jobs created inside [block] (while the caller holds the manager lock) start with [plan]. */
    internal fun <T> withPlan(plan: JobPlan, block: () -> T): T {
        armed = plan.takeUnless { it.isDefault }
        try { return block() } finally { armed = null }
    }

    /** Called by the manager for each new job before it is started. */
    internal fun adopt(id: String) {
        val plan = armed ?: return
        prefs.edit().putLong("start:$id", plan.startAtMs).putBoolean("charge:$id", plan.needsCharging).apply()
    }

    fun planOf(id: String) = JobPlan(prefs.getLong("start:$id", 0L), prefs.getBoolean("charge:$id", false))
    fun clearPlan(id: String) { prefs.edit().remove("start:$id").remove("charge:$id").apply() }
    private fun rank(id: String) = prefs.getInt("rank:$id", 0)

    /** «قدّمه»: this queued job goes before the others. */
    fun moveToFront(id: String, jobs: List<DownloadJob>) {
        val lowest = jobs.filter { it.state == DownloadState.QUEUED }.minOfOrNull { rank(it.id) } ?: 0
        prefs.edit().putInt("rank:$id", lowest - 1).remove("start:$id").remove("charge:$id").apply()
    }

    /** «اخّره»: this queued job goes after the others. */
    fun moveToBack(id: String, jobs: List<DownloadJob>) {
        val highest = jobs.filter { it.state == DownloadState.QUEUED }.maxOfOrNull { rank(it.id) } ?: 0
        prefs.edit().putInt("rank:$id", highest + 1).apply()
    }

    fun forget(id: String) {
        prefs.edit().remove("start:$id").remove("charge:$id").remove("rank:$id").apply()
        publish(id, null)
    }

    private fun publish(id: String, reason: WaitReason?) {
        val now = _waiting.value
        if (now[id] == reason) return
        _waiting.value = if (reason == null) now - id else now + (id to reason)
    }

    fun device(): DeviceState {
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 100
        val charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val manager = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = manager?.activeNetwork?.let(manager::getNetworkCapabilities)
        val onWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        return DeviceState(onWifi, percent, charging, System.currentTimeMillis())
    }

    private fun reasonFor(id: String, device: DeviceState) = waitReason(_rules.value, planOf(id), device)

    /** Returns when [id] may take a download slot: its rules allow it and it is first among the ready queued jobs. */
    internal suspend fun awaitTurn(id: String, jobs: () -> List<DownloadJob>) {
        try {
            while (true) {
                val all = jobs()
                val me = all.firstOrNull { it.id == id }
                if (me == null || me.state != DownloadState.QUEUED) return
                val device = device()
                val reason = reasonFor(id, device)
                publish(id, reason)
                if (reason == null) {
                    val first = all.filter { it.state == DownloadState.QUEUED && reasonFor(it.id, device) == null }
                        .minWithOrNull(compareBy<DownloadJob>({ rank(it.id) }, { it.createdAt }))
                    if (first == null || first.id == id) return
                }
                delay(if (reason == null) 500L else 5_000L)
            }
        } finally {
            publish(id, null)
        }
    }
}
