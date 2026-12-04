package dev.eggplayer.navidrome.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PodcastEpisodesTest {
    @Test
    fun `a finished latest episode hides the show even if older episodes are unplayed`() {
        val older = audio("rss-older", "Older episode", date = 10L)
        val latest = audio("rss-latest", "Latest episode", date = 20L)

        val episodes = latestUnfinishedEpisodes(listOf(previous(older, latest))) { if (it == latest) -1L else 0L }

        assertEquals(emptyList<UnfinishedPodcastEpisode>(), episodes)
    }

    @Test
    fun `latest playable episodes keep resume progress and are ordered by publication date`() {
        val undated = audio("rss-undated", "First in the feed", date = 0L)
        val anotherUndated = audio("rss-another", "Second in the feed", date = 0L)
        val resumed = upload("abcdefghijk", "Newer show", date = 20L)
        val legacyVideo = upload("12345678901", "Unavailable video", date = 30L)
            .copy(youtubeAudioId = null, legacyYouTubeVideoId = "12345678901")
        val rssShow = previous(undated, anotherUndated)
        val youtubeShow = previous(legacyVideo, resumed).copy(url = "https://example.org/youtube")

        val episodes = latestUnfinishedEpisodes(listOf(rssShow, youtubeShow)) { if (it == resumed) 25_000L else 0L }

        assertEquals(listOf(UnfinishedPodcastEpisode(youtubeShow, resumed, 25_000L),
            UnfinishedPodcastEpisode(rssShow, undated, 0L)), episodes)
    }

    @Test
    fun `adding a matching RSS episode keeps the existing YouTube playback ID`() {
        val upload = upload("abcdefghijk", "A new episode")
        val rss = audio("rss-current", "A new episode!", date = 20L)

        val merged = mergePodcastEpisodes(listOf(rss), listOf(upload), previous(upload), sameAudioFeed = false)

        assertEquals(listOf(rss.copy(id = upload.id)), merged.episodes)
        assertEquals(mapOf(rss.id to upload.id), merged.aliases)
        assertNull(merged.episodes.single().youtubeAudioId)
    }

    @Test
    fun `existing RSS identities win when an upload appears later`() {
        val upload = upload("abcdefghijk", "A new episode")
        val rss = audio("rss-existing", "A new episode", date = 20L)
        val old = previous(upload).copy(seenEpisodeIds = listOf(rss.id))

        val merged = mergePodcastEpisodes(listOf(rss), listOf(upload), old, sameAudioFeed = true)

        assertEquals(listOf(rss), merged.episodes)
        assertEquals(emptyMap<String, String>(), merged.aliases)
    }

    @Test
    fun `an explicit video link matches when the titles differ`() {
        val upload = upload("abcdefghijk", "The video title")
        val rss = audio("rss-released", "The publisher title", date = 20L)
            .copy(youtubeReference = upload.youtubeAudioId)

        val merged = mergePodcastEpisodes(listOf(rss), listOf(upload), previous(upload), sameAudioFeed = false)

        assertEquals(listOf(rss.copy(id = upload.id)), merged.episodes)
        assertEquals(mapOf(rss.id to upload.id), merged.aliases)
    }

    @Test
    fun `ambiguous titles cannot merge unrelated uploads`() {
        val first = upload("abcdefghijk", "Weekly check-in", date = 10L)
        val second = upload("12345678901", "Weekly check-in", date = 30L)
        val rss = audio("rss-current", "Weekly check-in", date = 20L)

        val merged = mergePodcastEpisodes(listOf(rss), listOf(first, second), previous(first, second), sameAudioFeed = true)

        assertEquals(listOf(second, rss, first), merged.episodes)
        assertEquals(emptyMap<String, String>(), merged.aliases)
    }

    @Test
    fun `legacy saved audio migrates by enclosure identity`() {
        val id = "abcdefghijk"
        val legacy = audio("yt-$id", "Old title", date = 10L).copy(legacyYouTubeVideoId = id)
        val rss = audio("rss-current", "Publisher title", date = 20L).copy(episodeUrl = legacy.episodeUrl)
        val upload = upload(id, "Old title")

        val merged = mergePodcastEpisodes(listOf(rss), listOf(upload), previous(legacy), sameAudioFeed = true)

        assertEquals(listOf(rss.copy(id = legacy.id)), merged.episodes)
        assertEquals(mapOf(rss.id to legacy.id), merged.aliases)
    }

    private fun previous(vararg tracks: Track) = PodcastShow("https://example.org/feeds", "Channel", null, tracks.toList())

    private fun audio(id: String, title: String, date: Long) = Track(id, title, "Podcast", "Podcast", null, null,
        null, 0, episodeUrl = "https://example.org/$id.mp3", isEpisode = true, episodePublishedAt = date)

    private fun upload(id: String, title: String, date: Long = 10L) = Track("yt-$id", title, "Channel", "Channel",
        null, null, null, 0, isEpisode = true, youtubeAudioId = id, episodePublishedAt = date)
}
