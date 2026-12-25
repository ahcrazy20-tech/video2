package com.ahcrazy.video2.data

import android.content.Context
import com.ahcrazy.video2.core.net.KeyStatus
import com.ahcrazy.video2.core.net.KeyTestResult
import com.ahcrazy.video2.core.net.KeyTester
import org.json.JSONArray
import org.json.JSONObject

/**
 * The daily check of every saved key: is it still accepted, how quickly does its provider answer, and (Gemini) which Google project
 * does it belong to. Quota belongs to the project, so two Gemini keys of one project are one key's worth of quota, which the key
 * list alone never shows. The check asks each provider for its model list (no text request, so it spends none of the key's free
 * quota) and keeps only the last four characters of a key. Findings go to the log (`keys:`) and to a card in Settings.
 */
internal object KeyDoctor {
    private const val PREFS = "key-doctor"
    private const val DAY_MS = 24 * 3_600_000L

    /** One saved key: [slot] counts from 1 inside its provider, [tail] is the last four characters (what the key list shows too). */
    data class Entry(val provider: String, val slot: Int, val tail: String, val status: KeyStatus, val ms: Long, val models: Int, val project: String?)
    data class Report(val at: Long, val entries: List<Entry>)

    enum class Kind { REJECTED, SAME_PROJECT }
    /** [other] is, for SAME_PROJECT, the provider id of the first key of that project. */
    data class Finding(val kind: Kind, val provider: String, val slot: Int, val tail: String, val other: String = "")

    data class Counts(val working: Int, val resting: Int, val rejected: Int, val unclear: Int)

    /** Providers worth checking: everything in the key list plus the Gemini backup slots. */
    fun providers(): List<String> = (AppSettings.apiKeyRows.map { it.first } + AppSettings.geminiSlots).distinct()

    /**
     * Checks every key of [providers] with [quick]; a provider that cannot be checked from here ([KeyStatus.UNSUPPORTED], e.g. Azure)
     * is left out of the report instead of being counted as fine.
     */
    fun check(providers: List<String>, keysOf: (String) -> List<String>, quick: (String, String) -> KeyTestResult,
              now: () -> Long = System::currentTimeMillis, clock: () -> Long = System::nanoTime): Report {
        val entries = ArrayList<Entry>()
        for (p in providers) keysOf(p).forEachIndexed { i, key ->
            val t0 = clock()
            val r = quick(p, key)
            val ms = (clock() - t0) / 1_000_000L
            if (r.status != KeyStatus.UNSUPPORTED) entries += Entry(p, i + 1, key.takeLast(4), r.status, ms, r.models.size, r.project)
        }
        return Report(now(), entries)
    }

    fun counts(r: Report) = Counts(
        working = r.entries.count { it.status == KeyStatus.VALID },
        resting = r.entries.count { it.status == KeyStatus.RATE_LIMITED },
        rejected = r.entries.count { it.status == KeyStatus.INVALID },
        unclear = r.entries.count { it.status == KeyStatus.ERROR })

    /** What needs the person's attention: keys the provider rejects, and Gemini keys that share a project (and so one quota). */
    fun findings(r: Report): List<Finding> {
        val out = ArrayList<Finding>()
        r.entries.filter { it.status == KeyStatus.INVALID }.forEach { out += Finding(Kind.REJECTED, it.provider, it.slot, it.tail) }
        r.entries.filter { it.provider.startsWith("gemini") && it.project != null && it.status != KeyStatus.INVALID }
            .groupBy { it.project }.values.filter { it.size >= 2 }.forEach { same ->
                same.drop(1).forEach { out += Finding(Kind.SAME_PROJECT, it.provider, it.slot, it.tail, other = same.first().provider) }
            }
        return out
    }

    private fun name(provider: String): String {
        val row = AppSettings.apiKeyRows.firstOrNull { it.first == provider }?.second?.removePrefix("مفتاح ")
        return row ?: provider
    }

    fun describe(f: Finding, ar: Boolean): String = when (f.kind) {
        Kind.REJECTED -> if (ar) "${name(f.provider)} (••••${f.tail}): المزود رفض المفتاح، غالبًا اتمسح أو اتغير. اتأكد منه أو احذفه." else
            "${name(f.provider)} (••••${f.tail}): the provider rejects this key; it was probably deleted or renewed."
        Kind.SAME_PROJECT -> if (ar) "${name(f.provider)} (••••${f.tail}): من نفس مشروع Google بتاع ${name(f.other)}، يعني الاتنين ليهم كوتة واحدة. مفتاح من مشروع تاني بيزود الكوتة فعلًا."
            else "${name(f.provider)} (••••${f.tail}): same Google project as ${name(f.other)}, so both share one quota. A key from another project adds quota."
    }

    fun summaryLine(r: Report, ar: Boolean): String {
        val c = counts(r)
        return if (ar) "${c.working} شغّال · ${c.resting} واقف مؤقتًا · ${c.rejected} مرفوض · ${c.unclear} مش واضح (نت؟)"
        else "${c.working} working · ${c.resting} resting · ${c.rejected} rejected · ${c.unclear} unclear (offline?)"
    }

    fun toJson(r: Report): String = JSONObject().put("at", r.at).put("e", JSONArray(r.entries.map { e ->
        JSONObject().put("p", e.provider).put("n", e.slot).put("t", e.tail).put("s", e.status.name).put("ms", e.ms).put("m", e.models).put("j", e.project ?: "")
    })).toString()

    fun fromJson(json: String): Report? = runCatching {
        val o = JSONObject(json)
        val a = o.getJSONArray("e")
        Report(o.getLong("at"), (0 until a.length()).map { i ->
            val e = a.getJSONObject(i)
            Entry(e.getString("p"), e.getInt("n"), e.getString("t"), KeyStatus.valueOf(e.getString("s")), e.optLong("ms"), e.optInt("m"), e.optString("j").ifBlank { null })
        })
    }.getOrNull()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun lastReport(context: Context): Report? = prefs(context).getString("report", null)?.let(::fromJson)

    /** Checks all keys now (blocking: call off the main thread), saves the report and writes what it found to the log. */
    fun runNow(context: Context, settings: AppSettings, tester: KeyTester = KeyTester(), now: Long = System.currentTimeMillis()): Report {
        val report = check(providers(), settings::getKeys, tester::quick, now = { now })
        prefs(context).edit().putString("report", toJson(report)).putLong("last", now).apply()
        val c = counts(report)
        DiagLog.log("keys", "checked ${report.entries.size} keys: ${c.working} working, ${c.resting} resting, ${c.rejected} rejected, ${c.unclear} unclear" +
            (report.entries.filter { it.status == KeyStatus.VALID }.maxByOrNull { it.ms }?.let { ", slowest answer ${it.provider} ${it.ms} ms" } ?: ""))
        findings(report).forEach { DiagLog.log("keys", describe(it, ar = false)) }
        return report
    }

    /** Once a day, in the background; nothing happens (and nothing is recorded) while no key is saved. */
    fun refreshIfDue(context: Context, settings: AppSettings, now: Long = System.currentTimeMillis()) {
        if (now - prefs(context).getLong("last", 0L) < DAY_MS) return
        if (providers().none { settings.hasKey(it) }) return
        runNow(context, settings, now = now)
    }
}
