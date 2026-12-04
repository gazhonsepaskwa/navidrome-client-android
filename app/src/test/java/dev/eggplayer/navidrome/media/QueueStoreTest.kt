package dev.eggplayer.navidrome.media

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueStoreTest {
    @Test
    fun `unreadable entries before the current track preserve its position`() {
        val record = queue(JSONArray().put(JSONObject()).put(song("first")).put(song("playing")), index = 2)

        val restored = requireNotNull(decodeSavedQueue(record))

        assertEquals(listOf("first", "playing"), restored.tracks.map { it.id })
        assertEquals(1, restored.index)
        assertEquals(8_000L, restored.position)
        assertTrue(restored.shuffle)
        assertEquals(2, restored.repeat)
    }

    @Test
    fun `obsolete video in the current slot falls forward without reusing its playback position`() {
        val obsolete = song("yt-abcdefghijk").put("youtubeVideoId", "abcdefghijk")
        val audio = song("yt-12345678901").put("youtubeAudioId", "12345678901")
        val record = queue(JSONArray().put(song("first")).put(obsolete).put(audio), index = 1)

        val restored = requireNotNull(decodeSavedQueue(record))

        assertEquals(listOf("first", "yt-12345678901"), restored.tracks.map { it.id })
        assertEquals(1, restored.index)
        assertEquals(0L, restored.position)
        assertFalse(restored.tracks[1].canDownload)
    }

    @Test
    fun `obsolete last entry falls back to the previous playable track`() {
        val record = queue(JSONArray().put(song("first")).put("invalid"), index = 1)

        val restored = requireNotNull(decodeSavedQueue(record))

        assertEquals("first", restored.tracks[restored.index].id)
        assertEquals(0L, restored.position)
    }

    @Test
    fun `old YouTube episode with an audio enclosure remains playable`() {
        val old = song("yt-abcdefghijk").put("youtubeVideoId", "abcdefghijk")
            .put("episodeUrl", "https://example.org/episode.mp3")
        val restored = decodeSavedQueue(queue(JSONArray().put(old), index = 0))

        assertNotNull(restored)
        assertTrue(restored!!.tracks.single().canDownload)
        assertEquals(8_000L, restored.position)
    }

    @Test
    fun `unplayable queue does not restore`() {
        val record = queue(JSONArray().put(JSONObject()).put("invalid"), index = 0)

        assertNull(decodeSavedQueue(record))
    }

    private fun song(id: String) = JSONObject().put("id", id)

    private fun queue(tracks: JSONArray, index: Int) = JSONObject().put("tracks", tracks).put("index", index)
        .put("position", 8_000L).put("shuffle", true).put("repeat", 2)
}
