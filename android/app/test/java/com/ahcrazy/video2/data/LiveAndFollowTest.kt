package com.ahcrazy.video2.data

import com.ahcrazy.video2.data.follow.EpisodeLinks
import com.ahcrazy.video2.data.live.LiveSegmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LiveAndFollowTest {
    @Test fun silenceIsNeverSentAndSpeechIsCut() {
        val segmenter = LiveSegmenter()
        val quiet = ShortArray(1600)
        repeat(100) { assertNull(segmenter.push(quiet, quiet.size)) }
        val voice = ShortArray(1600) { if (it % 2 == 0) 3000 else -3000 }
        var piece: ShortArray? = null
        repeat(70) { piece = piece ?: segmenter.push(voice, voice.size) }
        assertNotNull(piece)
        assertEquals(44 + piece!!.size * 2, LiveSegmenter.wav(piece!!).size)
    }

    @Test fun episodeLinksStayOnTheSiteAndLookLikeEpisodes() {
        val html = """<a href="/show/episode-2">2</a><a class="x" href="https://other.com/episode-3">x</a><a href="/about">a</a>"""
        assertEquals(listOf("https://site.com/show/episode-2"), EpisodeLinks.pageLinks(html, "https://site.com/show"))
        assertEquals(listOf("https://y.com/w?v=1&t=2"),
            EpisodeLinks.feedLinks("""<feed><entry><link rel="alternate" href="https://y.com/w?v=1&amp;t=2"/></entry></feed>"""))
        assertEquals("https://www.youtube.com/feeds/videos.xml?playlist_id=PL1", EpisodeLinks.youtubeFeed("https://www.youtube.com/playlist?list=PL1"))
    }
}
