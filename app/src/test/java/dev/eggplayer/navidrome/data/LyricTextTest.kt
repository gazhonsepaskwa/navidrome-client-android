package dev.eggplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class LyricTextTest {
    @Test
    fun `LRC keeps repeated lines in time order and applies its offset`() {
        val lyrics = parseLyrics("[ar:Example]\n[offset:+250]\n[00:05][00:01.50]A repeated line\n[00:03.123]Another line")

        assertTrue(lyrics.synced)
        assertEquals(listOf(1250L, 2873L, 4750L), lyrics.lines.map(LyricLine::startMs))
        assertEquals(lyrics, parseLyrics(lyrics.asSidecar()))
    }

    @Test
    fun `plain text preserves verse breaks and exports without timestamps`() {
        val input = "An opening line\n\nAnother verse"
        val lyrics = parseLyrics(input)

        assertFalse(lyrics.synced)
        assertEquals("$input\n", lyrics.asSidecar())
        assertTrue(parseLyrics("[ar:Example]\n[00:01.00]").lines.isEmpty())
    }

    @Test
    fun `estimated timing advances in line order within the song`() {
        val plain = parseLyrics("An opening line\nA longer second line\nA short end")
        val timed = estimateLyrics(plain, 38_000)

        assertTrue(timed.estimated)
        assertEquals(plain.lines.map(LyricLine::text), timed.lines.map(LyricLine::text))
        val starts = timed.lines.map { requireNotNull(it.startMs) }
        assertTrue(starts.zipWithNext().all { (a, b) -> a < b })
        assertTrue(starts.all { it in 0 until 38_000L })
        assertEquals(timed, estimateLyrics(timed, 40_000))
    }

    @Test
    fun `lookup prefers a matching timed result and ignores unrelated versions`() {
        val track = Track("1", "Sample Song", "Sample Artist", "Example Record", null, null, null, 180)
        val results = """
            [
                {"trackName":"Sample Song","artistName":"Sample Artist","albumName":"Example Record",
                    "duration":180,"plainLyrics":"An untimed entry"},
                {"trackName":"Sample Song","artistName":"Sample Artist","albumName":"Example Record",
                    "duration":162,"syncedLyrics":"[00:01.50]The wrong version"},
                {"trackName":"Sample Song","artistName":"Someone Else","duration":180,
                    "syncedLyrics":"[00:01.50]The wrong artist"},
                {"trackName":"Sample Song","artistName":"Sample Artist","albumName":"Another Record",
                    "duration":182,"syncedLyrics":"[00:01.50]The matching lyrics"}
            ]
        """.trimIndent()

        assertEquals(LyricLine("The matching lyrics", 1500L), selectLyrics(results, track, 180_000)?.lines?.single())
        assertNull(selectLyrics(results, track.copy(duration = 220), 220_000))
    }
}
