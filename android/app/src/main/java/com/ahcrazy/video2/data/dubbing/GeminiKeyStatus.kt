package com.ahcrazy.video2.data.dubbing

import com.ahcrazy.video2.core.net.UsageLedger
import com.ahcrazy.video2.core.net.usageKey
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One model that a key rests, why, and until when (epoch ms). */
internal data class KeyRest(val model: String, val untilMs: Long, val why: String)

internal fun restsOf(ledger: UsageLedger?, slot: String): List<KeyRest> {
    val l = ledger ?: return emptyList()
    val key = usageKey(slot)
    return l.parkedPairs().filter { it.first == key }.map { (_, model, until) -> KeyRest(model, until, l.parkedReason(key, model)) }
}

private fun whyAr(why: String) = when (why) {
    "daily" -> "حصة اليوم لموديل خلصت"
    "zero" -> "الموديل ده مالوش حصة مجانية على المفتاح"
    "project" -> "حصة المشروع كلها خلصت (أو الفوترة)"
    "bare" -> "جوجل رفض 3 مرات ورا بعض"
    "404" -> "جوجل مش لاقي الموديل (404)"
    "" -> "حصة"
    else -> why
}

/** The one line under a key: working, or which models rest, until when (in [zone]) and why. */
internal fun keyStatusLine(rests: List<KeyRest>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val active = rests.filter { it.untilMs > nowMs }
    if (active.isEmpty()) return "شغال · مفيش موديل واقف"
    val fmt = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
    val parts = active.groupBy { it.untilMs to it.why }.map { (k, v) ->
        val names = v.map { it.model }.sorted().let { if (it.size > 3) it.take(3).joinToString("، ") + " +${it.size - 3}" else it.joinToString("، ") }
        val reason = k.second.substringBefore(" (")
        val peer = k.second.substringAfter(" (", "").removeSuffix(")")
        val note = if (peer.isEmpty()) "" else " (من مفتاح تاني بنفس المشروع: $peer)"
        "$names واقف لحد ${fmt.format(Instant.ofEpochMilli(k.first))}، السبب: ${whyAr(reason)}$note"
    }
    return parts.joinToString(" | ")
}
