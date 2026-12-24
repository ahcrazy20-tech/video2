package com.ahcrazy.video2

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android's ICU regex engine rejects a bare `{` or `}` that the desktop JVM accepts (build 468 crashed on `\{\\[^}]*}`),
 * so JVM tests alone never see it. This reads every regex literal in the app sources and fails on one.
 */
class RegexAndroidSafetyTest {
    private val literal = Regex("(?:Regex|toRegex|Pattern\\.compile|replace|split|matches|containsMatchIn|find|findAll|replaceFirst)\\(\\s*(\"\"\".*?\"\"\"|\"(?:[^\"\\\\]|\\\\.)*\")", RegexOption.DOT_MATCHES_ALL)

    private fun unescape(raw: String): String {
        if (raw.startsWith("\"\"\"")) return raw.substring(3, raw.length - 3)
        val body = raw.substring(1, raw.length - 1)
        return Regex("\\\\(.)").replace(body) { m ->
            when (m.groupValues[1]) { "n" -> "\n"; "t" -> "\t"; else -> m.groupValues[1] }
        }
    }

    /** Position of a bare brace outside a character class that is not part of a {n} / {n,m} quantifier, or -1. */
    internal fun bareBrace(p: String): Int {
        var i = 0
        var inClass = false
        val quantifier = Regex("^\\{\\d+(,\\d*)?}")
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> {
                    // \p{L}, \P{L}, \x{1F600}, \N{name}: the braces belong to the escape.
                    if (i + 2 < p.length && p[i + 1] in "pPxN" && p[i + 2] == '{') {
                        val close = p.indexOf('}', i + 3)
                        i = if (close < 0) return i + 2 else close + 1
                    } else i += 2
                    continue
                }
                c == '[' && !inClass -> inClass = true
                c == ']' && inClass -> inClass = false
                !inClass && c == '{' -> {
                    val m = quantifier.find(p.substring(i))
                    if (m == null) return i
                    i += m.value.length; continue
                }
                !inClass && c == '}' -> return i
            }
            i++
        }
        return -1
    }

    @Test fun detectsTheBuild468Pattern() {
        assertTrue(bareBrace("\\{\\\\[^}]*}") >= 0)
        assertTrue(bareBrace("\\{\\\\[^}]*\\}") < 0)
        assertTrue(bareBrace("[a-z]{2,3}(?:-x){0,3}\\p{L}{1}") < 0)
    }

    @Test fun noRegexInTheAppHasABareBrace() {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val problems = mutableListOf<String>()
        root.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            for (m in literal.findAll(file.readText())) {
                val pattern = unescape(m.groupValues[1])
                if (('{' in pattern || '}' in pattern) && bareBrace(pattern) >= 0) problems += "${file.name}: $pattern"
            }
        }
        assertTrue("Regex with a bare brace (Android rejects it): $problems", problems.isEmpty())
    }
}
