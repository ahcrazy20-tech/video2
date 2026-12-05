package com.ahcrazy.video2

import com.ahcrazy.video2.core.net.TranslationCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun sameBatchIsServedFromDiskIncludingMultiLineAndBackslashes() {
        val cache = TranslationCache(tmp.newFolder("c"))
        val key = TranslationCache.key("en", "ar", "sys", listOf("a", "b"))
        val value = listOf("سطر\nتاني", "a\\nb \\ c")
        cache.put(key, value)
        assertEquals(value, TranslationCache(tmp.root.resolve("c")).get(key, 2))
    }

    @Test fun differentContextOrWrongSizeIsAMiss() {
        val cache = TranslationCache(tmp.newFolder("c2"))
        cache.put(TranslationCache.key("en", "ar", "sys", listOf("a")), listOf("x"))
        assertNull(cache.get(TranslationCache.key("en", "ar", "other", listOf("a")), 1))
        assertNull(cache.get(TranslationCache.key("en", "ar", "sys", listOf("a")), 2))
        cache.put(TranslationCache.key("en", "ar", "s", listOf("b")), listOf(" "))
        assertNull(cache.get(TranslationCache.key("en", "ar", "s", listOf("b")), 1))
    }

    @Test fun oldestEntriesAreDroppedPastTheLimit() {
        val dir = tmp.newFolder("c3")
        val cache = TranslationCache(dir, maxEntries = 3)
        repeat(6) { i -> cache.put(TranslationCache.key("en", "ar", "s", listOf("l$i")), listOf("t$i")); Thread.sleep(5) }
        assertEquals(3, dir.listFiles()!!.size)
    }
}
