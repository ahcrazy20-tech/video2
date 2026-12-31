package com.ahcrazy.video2.core.util

import java.util.Locale

/** Opaque speaker IDs supplied by the source. Blank or explicit uncertainty is not an identity. */
internal object KnownSpeaker {
    private val unknown = setOf("unknown", "unsure", "none", "null", "undefined", "n/a", "?", "-", "غير معروف", "غير محدد", "مجهول")

    fun label(raw: String): String? = raw.trim().takeIf {
        it.isNotBlank() && it.lowercase(Locale.ROOT) !in unknown
    }
}
