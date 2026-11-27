package dev.groove.navidrome.data

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

private const val RSS_ART = "rss-art:"
private const val MAX_FEED_BYTES = 5_000_000L
private val subscriptionsKey = BrowseKey<List<PodcastShow>>("rss-subscriptions")

internal fun isPodcastLabel(name: String) =
    name.trim().equals("podcast", ignoreCase = true) || name.trim().equals("podcasts", ignoreCase = true)

internal fun podcastUrl(value: String): HttpUrl? =
    value.takeIf { it.length <= 8192 }?.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.host != MediaAddress.HOST
    }

internal fun podcastArtwork(cover: String) =
    if (cover.startsWith(RSS_ART)) podcastUrl(cover.removePrefix(RSS_ART)) else null

data class PodcastShow(val url: String, val title: String, val cover: String?, val episodes: List<Track>) {
    val id: String = digest("SHA-256", url)

    internal fun toJson() = JSONObject().put("url", url).put("title", title).put("cover", cover)
        .put("episodes", JSONArray().apply { episodes.forEach { put(it.toJson()) } })

    companion object {
        internal fun from(value: JSONObject) = PodcastShow(value.getString("url"), value.getString("title"),
            value.text("cover"), value.optJSONArray("episodes").objects(Track::from))
    }
}

class PodcastStore(context: Context, private val http: OkHttpClient) {
    private val subscriptions = context.getSharedPreferences("groove_podcasts", Context.MODE_PRIVATE)
    private val positions = context.getSharedPreferences("groove_episode_positions", Context.MODE_PRIVATE)
    private val _positionRevision = MutableStateFlow(0)
    val positionRevision = _positionRevision.asStateFlow()

    fun shows(server: Server) = server.browseCache.entry(subscriptionsKey).value

    suspend fun loadShows(server: Server) {
        server.browseCache.entry(subscriptionsKey).update { it ?: readShows(server) }
    }

    private suspend fun readShows(server: Server) = withContext(Dispatchers.IO) {
        val prefix = "${server.key}:"
        subscriptions.all.mapNotNull { (key, value) ->
            if (!key.startsWith(prefix) || value !is String) null
            else runCatching { PodcastShow.from(JSONObject(value)) }.getOrNull()
        }.sortedBy { it.title.lowercase() }
    }

    suspend fun follow(server: Server, address: String): PodcastShow {
        val show = fetch(address)
        save(server, show)
        return show
    }

    suspend fun refresh(server: Server, show: PodcastShow) {
        val updated = fetch(show.url)
        save(server, updated, existingOnly = true)
    }

    suspend fun unfollow(server: Server, show: PodcastShow) {
        server.browseCache.entry(subscriptionsKey).update { previous ->
            val shows = previous ?: readShows(server)
            subscriptions.edit().remove(key(server, show.id)).apply()
            shows.filterNot { it.id == show.id }
        }
    }

    fun position(server: Server, track: Track): Long = positions.getLong(key(server, track.id), 0L)

    fun savePosition(server: Server, track: Track, position: Long) {
        if (!track.isEpisode || position(server, track) == position) return
        positions.edit().putLong(key(server, track.id), position).apply()
        _positionRevision.update { it + 1 }
    }

    private suspend fun save(server: Server, show: PodcastShow, existingOnly: Boolean = false) {
        server.browseCache.entry(subscriptionsKey).update { previous ->
            val shows = previous ?: readShows(server)
            val current = shows.firstOrNull { it.id == show.id }
            if (current == show || (existingOnly && current == null)) return@update shows
            subscriptions.edit().putString(key(server, show.id), show.toJson().toString()).apply()
            (shows.filterNot { it.id == show.id } + show).sortedBy { it.title.lowercase() }
        }
    }

    private fun key(server: Server, id: String) = "${server.key}:$id"

    private suspend fun fetch(address: String): PodcastShow {
        val url = podcastUrl(address.trim())?.newBuilder()?.fragment(null)?.build()
            ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS podcast feed URL.")
        val (base, bytes) = http.newCall(Request.Builder().url(url).header("Accept",
            "application/rss+xml, application/xml, text/xml, */*").build()).readResponse { response ->
            val source = response.body?.source() ?: throw ServerException("This feed returned an empty response.")
            if (source.request(MAX_FEED_BYTES + 1)) throw ServerException("This RSS feed is larger than 5 MB.")
            response.request.url to source.readByteArray()
        }
        return withContext(Dispatchers.Default) {
            try {
                parseFeed(url, base, bytes)
            } catch (_: XmlPullParserException) {
                throw ServerException("This address did not return a readable podcast RSS feed.")
            }
        }
    }
}

private data class RssEpisode(val title: String?, val guid: String?, val audio: HttpUrl, val image: String?, val duration: Int)

private fun parseFeed(url: HttpUrl, base: HttpUrl, bytes: ByteArray): PodcastShow {
    val xml = Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    xml.setInput(bytes.inputStream(), null)
    if (xml.nextTag() != XmlPullParser.START_TAG || xml.name != "rss") {
        throw ServerException("Enter the show’s RSS feed URL.")
    }
    var title: String? = null
    var cover: String? = null
    var hasChannel = false
    val episodes = mutableListOf<RssEpisode>()
    xml.children {
        if (name != "channel" || hasChannel) return@children
        hasChannel = true
        children {
            when (name) {
                "title" -> title = nextText().trim().take(512).takeIf(String::isNotEmpty)
                "image" -> {
                    var image = attribute("href")
                    if (image == null) children { if (name == "url") image = nextText().trim() }
                    cover = base.artwork(image) ?: cover
                }
                "item" -> episode(base)?.let(episodes::add)
            }
        }
    }
    if (!hasChannel) throw ServerException("This RSS feed is missing a podcast channel.")
    val name = title ?: url.host
    val tracks = episodes.map { episode ->
        Track(
            id = "rss-${digest("SHA-256", "$url\n${episode.guid ?: episode.audio}")}",
            title = episode.title ?: "Untitled episode",
            artist = name,
            album = name,
            albumId = null,
            artistId = null,
            cover = episode.image ?: cover,
            duration = episode.duration,
            episodeUrl = episode.audio.toString(),
            isEpisode = true,
        )
    }.distinctBy(Track::id)
    return PodcastShow(url.toString(), name, cover, tracks)
}

private fun XmlPullParser.episode(base: HttpUrl): RssEpisode? {
    var title: String? = null
    var guid: String? = null
    var audio: HttpUrl? = null
    var image: String? = null
    var duration = 0
    children {
        when (name) {
            "title" -> title = nextText().trim().take(512).takeIf(String::isNotEmpty)
            "guid" -> guid = nextText().trim().takeIf(String::isNotEmpty)
            "duration" -> {
                val parts = nextText().trim().split(':').map { it.toIntOrNull() }
                if (parts.size <= 3 && parts.all { it != null && it >= 0 }) {
                    duration = parts.fold(0L) { seconds, value -> seconds * 60 + requireNotNull(value) }
                        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            "image" -> image = base.artwork(attribute("href")) ?: image
            "enclosure" -> {
                val type = attribute("type")
                if (audio == null && (type.isNullOrBlank() || type.startsWith("audio/", true) ||
                        type.equals("application/octet-stream", true))) {
                    audio = base.media(attribute("url"))
                }
            }
        }
    }
    return audio?.let { RssEpisode(title, guid, it, image, duration) }
}

private fun HttpUrl.media(value: String?): HttpUrl? = value?.trim()?.takeIf(String::isNotEmpty)
    ?.let(::resolve)?.toString()?.let(::podcastUrl)

private fun HttpUrl.artwork(value: String?) = media(value)?.let { "$RSS_ART$it" }

private fun XmlPullParser.attribute(name: String): String? = getAttributeValue(null, name)

private inline fun XmlPullParser.children(read: XmlPullParser.() -> Unit) {
    val parent = depth
    while (true) {
        when (next()) {
            XmlPullParser.END_DOCUMENT -> return
            XmlPullParser.END_TAG -> if (depth == parent) return
            XmlPullParser.START_TAG -> if (depth == parent + 1) read()
        }
    }
}
