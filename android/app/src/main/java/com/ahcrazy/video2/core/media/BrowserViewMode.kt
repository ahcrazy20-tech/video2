package com.ahcrazy.video2.core.media

/**
 * "Desktop site" for one browser tab. Many sites hand a phone a player that only works inside their app
 * (or no direct file at all) and give the desktop page the real stream, so the capture finds more there.
 */
object DesktopSite {
    /** Used when the WebView's own user agent does not look like a Chrome one that can be rewritten. */
    const val FALLBACK_USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val platform = Regex("""\(Linux; Android[^)]*\)""")
    private val spaces = Regex("""\s+""")

    /** The phone's own Chrome user agent turned into the desktop one: same Chrome version, Linux desktop platform. */
    fun userAgent(mobile: String?): String {
        val base = mobile?.trim().orEmpty()
        if (!base.contains("Chrome/") || !platform.containsMatchIn(base)) return FALLBACK_USER_AGENT
        return base.replace(platform, "(X11; Linux x86_64)")
            .replace("Version/4.0 ", "")
            .replace(" Mobile Safari", " Safari")
            .replace(spaces, " ")
            .trim()
    }

    /**
     * Runs before the page's own scripts. A responsive page asks for `width=device-width`, which would keep the
     * phone layout even with a desktop user agent, so the viewport tag is replaced while the page is being parsed.
     */
    val VIEWPORT_SCRIPT: String = """
        (function () {
          if (window.__v2Desktop) return;
          window.__v2Desktop = true;
          var content = 'width=1024';
          function fix() {
            var meta = document.querySelector('meta[name="viewport"]');
            if (meta) { if (meta.getAttribute('content') !== content) meta.setAttribute('content', content); return; }
            if (!document.head) return;
            meta = document.createElement('meta');
            meta.name = 'viewport';
            meta.content = content;
            document.head.appendChild(meta);
          }
          fix();
          var watcher = new MutationObserver(fix);
          watcher.observe(document, { childList: true, subtree: true });
          document.addEventListener('DOMContentLoaded', function () {
            fix();
            setTimeout(function () { watcher.disconnect(); }, 1500);
          });
        })();
    """.trimIndent()
}

/** What the find-in-page bar shows next to the arrows. `active` is the 0-based match WebView reports. */
object FindInPage {
    const val MAX_QUERY = 120

    fun clean(query: String): String = query.take(MAX_QUERY)

    fun label(active: Int, total: Int, query: String, ar: Boolean): String = when {
        query.isBlank() -> ""
        total <= 0 -> if (ar) "مفيش نتايج" else "No matches"
        else -> "${active.coerceIn(0, total - 1) + 1} / $total"
    }

    /** Matches are searched only once the user typed something other than spaces. */
    fun shouldSearch(query: String): Boolean = query.isNotBlank()
}
