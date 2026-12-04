package dev.eggplayer.navidrome.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.time.OffsetDateTime

private val channelPattern = Regex("UC[A-Za-z0-9_-]{22}")
private val videoPattern = Regex("[A-Za-z0-9_-]{11}")
private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com")

internal fun validYouTubeVideoId(value: String) = videoPattern.matches(value)

internal fun isYouTubeThumbnail(cover: String) = podcastArtwork(cover)?.host?.let {
    it == "ytimg.com" || it.endsWith(".ytimg.com")
} == true

internal fun youtubeReference(value: String): String? {
    if (value.startsWith("yt:video:")) return value.removePrefix("yt:video:").takeIf(::validYouTubeVideoId)
    val url = podcastUrl(value) ?: return null
    val segments = url.pathSegments
    val id = when {
        url.host == "youtu.be" -> segments.firstOrNull()
        url.host in youtubeHosts && segments.firstOrNull() == "watch" -> url.queryParameter("v")
        url.host in youtubeHosts && segments.firstOrNull() in setOf("shorts", "live", "embed") -> segments.getOrNull(1)
        else -> null
    }
    return id?.takeIf(::validYouTubeVideoId)
}

internal fun youtubeFeedUrl(channelId: String): HttpUrl =
    "https://www.youtube.com/feeds/videos.xml".toHttpUrl().newBuilder()
        .addQueryParameter("channel_id", channelId).build()

private fun youtubeChannelUrl(address: String): HttpUrl? {
    val input = address.trim()
    return podcastUrl(if ("://" in input) input else "https://$input")?.takeIf { it.host in youtubeHosts }
}

internal fun youtubeHandle(address: String): String? {
    val input = address.trim()
    val candidate = if (input.startsWith('@')) input else youtubeChannelUrl(input)?.pathSegments?.firstOrNull()
    return candidate?.takeIf { it.startsWith('@') && it.length in 2..101 && it.none(Char::isWhitespace) }
}

internal suspend fun resolveYouTubeChannel(http: OkHttpClient, address: String, apiKey: String): String {
    val input = address.trim()
    val url = youtubeChannelUrl(input)
    val id = when {
        channelPattern.matches(input) -> input
        url?.pathSegments?.firstOrNull() == "channel" -> url.pathSegments.getOrNull(1)
        url?.pathSegments?.lastOrNull() == "videos.xml" -> url.queryParameter("channel_id")
        else -> null
    }
    if (id != null && channelPattern.matches(id)) return id
    val handle = youtubeHandle(input)
        ?: throw IllegalArgumentException("Enter a YouTube channel ID, channel URL, or @handle.")
    val key = apiKey.trim()
    require(key.isNotEmpty()) { "Use a channel ID or enter a YouTube Data API key to look up an @handle." }
    val endpoint = "https://www.googleapis.com/youtube/v3/channels".toHttpUrl().newBuilder()
        .addQueryParameter("part", "id").addQueryParameter("forHandle", handle).addQueryParameter("key", key).build()
    return http.newCall(Request.Builder().url(endpoint).build()).readResponse {
        val body = it.body?.string() ?: throw ServerException("YouTube returned an empty channel lookup.")
        with(JSONObject(body).optJSONArray("items")?.optJSONObject(0)?.optString("id")) {
            takeIf { id -> id != null && channelPattern.matches(id) } ?: throw ServerException("YouTube channel not found.")
        }
    }
}

internal data class YouTubeUploads(val title: String, val episodes: List<Track>)

internal suspend fun fetchYouTubeUploads(http: OkHttpClient, channel: String): YouTubeUploads {
    val channelUrl = youtubeFeedUrl(channel)
    // The Videos playlist excludes Shorts and livestreams.
    val uploads = channelUrl.newBuilder().removeAllQueryParameters("channel_id")
        .addQueryParameter("playlist_id", "UULF${channel.drop(2)}").build()
    val bytes = try {
        http.readPodcastFeed(uploads).second
    } catch (failure: ServerException) {
        if (failure.httpStatus !in listOf(404, 410)) throw failure
        val metadata = try {
            http.readPodcastFeed(channelUrl).second
        } catch (missing: ServerException) {
            if (missing.httpStatus !in listOf(404, 410)) throw missing
            throw ServerException("YouTube did not return an upload feed. Check the channel ID and try again.", missing.httpStatus)
        }
        return readYouTubeUploads(metadata).copy(episodes = emptyList())
    }
    return readYouTubeUploads(bytes)
}

private suspend fun readYouTubeUploads(bytes: ByteArray): YouTubeUploads = withContext(Dispatchers.Default) {
    try {
        val xml = podcastParser(bytes)
        if (xml.nextTag() != XmlPullParser.START_TAG || xml.name != "feed") {
            throw ServerException("YouTube did not return a readable upload feed.")
        }
        var title = ""
        var author = ""
        val entries = mutableListOf<Track>()
        xml.children {
            when (name) {
                "title" -> title = nextText().trim()
                "author" -> children { if (name == "name") author = nextText().trim() }
                "entry" -> {
                    var id = ""
                    var name = ""
                    var publishedAt = 0L
                    children {
                        when (this.name) {
                            "videoId" -> id = nextText().trim()
                            "title" -> name = nextText().trim()
                            "published" -> {
                                val value = nextText().trim()
                                publishedAt = runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrDefault(0L)
                            }
                        }
                    }
                    if (validYouTubeVideoId(id) && name.isNotEmpty()) {
                        entries += Track("yt-$id", name, "", "", null, null,
                            "rss-art:https://i.ytimg.com/vi/$id/hqdefault.jpg", 0, isEpisode = true,
                            youtubeAudioId = id, episodePublishedAt = publishedAt)
                    }
                }
            }
        }
        val channel = author.ifBlank { title }.ifBlank { throw ServerException("YouTube did not return a channel name.") }
        YouTubeUploads(channel, entries.distinctBy(Track::id).map { it.copy(artist = channel, album = channel) })
    } catch (_: XmlPullParserException) {
        throw ServerException("YouTube did not return a readable upload feed.")
    }
}
