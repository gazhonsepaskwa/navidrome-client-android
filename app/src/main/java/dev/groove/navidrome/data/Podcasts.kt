package dev.groove.navidrome.data

import android.content.Context
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

private const val RSS_ART = "rss-art:"
private const val MAX_FEED_BYTES = 5_000_000L
private val subscriptionsKey = BrowseKey<List<PodcastShow>>("rss-subscriptions")
private val titleSeparators = Regex("[^\\p{L}\\p{M}\\p{N}]+")

internal fun isPodcastLabel(name: String) =
    name.trim().equals("podcast", ignoreCase = true) || name.trim().equals("podcasts", ignoreCase = true)

internal fun podcastUrl(value: String): HttpUrl? =
    value.takeIf { it.length <= 8192 }?.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.host != MediaAddress.HOST
    }

internal fun podcastArtwork(cover: String) =
    if (cover.startsWith(RSS_ART)) podcastUrl(cover.removePrefix(RSS_ART)) else null

data class PodcastShow(
    val url: String, val title: String, val cover: String?, val episodes: List<Track>,
    val youtubeChannelId: String? = null, val audioFeed: String? = null,
    val seenEpisodeIds: List<String> = emptyList(),
    val importedAudioFeed: Boolean = false,
    val audioEpisodeAliases: Map<String, String> = emptyMap(),
    val importedYouTubeUploads: Boolean = false,
) {
    val id: String = digest("SHA-256", url)

    internal fun toJson() = JSONObject().put("url", url).put("title", title).put("cover", cover)
        .put("episodes", JSONArray().apply { episodes.forEach { put(it.toJson()) } })
        .put("youtubeChannelId", youtubeChannelId).put("audioFeed", audioFeed)
        .put("seenEpisodes", JSONArray(seenEpisodeIds)).apply {
            if (youtubeChannelId != null) put("importedAudioFeed", importedAudioFeed)
            if (importedYouTubeUploads) put("importedYouTubeUploads", true)
            if (audioEpisodeAliases.isNotEmpty()) put("audioEpisodeAliases", JSONObject(audioEpisodeAliases))
        }

    companion object {
        internal fun from(value: JSONObject): PodcastShow {
            val channel = value.text("youtubeChannelId")
            val imported = value.optBoolean("importedAudioFeed")
            val entries = value.optJSONArray("episodes").objects(Track::from)
            val cover = value.text("cover")?.takeUnless { channel != null && !imported && isYouTubeThumbnail(it) }
            val aliases = value.optJSONObject("audioEpisodeAliases")?.let { table ->
                table.keys().asSequence().mapNotNull { key -> table.text(key)?.let { key to it } }.toMap()
            }.orEmpty()
            return PodcastShow(value.getString("url"), value.getString("title"), cover,
                if (channel == null) entries else entries.filter { it.episodeUrl != null || it.youtubeAudioId != null },
                channel, value.text("audioFeed"),
                value.optJSONArray("seenEpisodes")?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty(),
                imported, aliases, value.optBoolean("importedYouTubeUploads"))
        }
    }
}

class PodcastStore(
    context: Context, private val http: OkHttpClient,
    private val onNewEpisodes: (Server, PodcastShow, List<Track>) -> Unit,
) {
    private val subscriptions = context.getSharedPreferences("groove_podcasts", Context.MODE_PRIVATE)
    private val positions = context.getSharedPreferences("groove_episode_positions", Context.MODE_PRIVATE)
    private val _positionRevision = MutableStateFlow(0)
    private val refreshLocks = ConcurrentHashMap<String, Mutex>()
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
        val show = fetchRss(address)
        save(server, show)
        return show
    }

    suspend fun followYouTube(server: Server, address: String, apiKey: String, audioFeed: String): PodcastShow {
        val channel = resolveYouTubeChannel(http, address, apiKey)
        val url = youtubeFeedUrl(channel).toString()
        val id = digest("SHA-256", url)
        return refreshLock(server, id).withLock {
            loadShows(server)
            val previous = shows(server).value?.firstOrNull { it.id == id }
            val feed = audioFeed.trim().ifEmpty { previous?.audioFeed }
            val updated = linkedAudioShow(url, channel, feed, previous, strictAudio = audioFeed.isNotBlank())
            save(server, updated, reportNew = previous != null)
            updated
        }
    }

    suspend fun setAudioFeed(server: Server, show: PodcastShow, address: String) {
        refreshLock(server, show.id).withLock {
            val current = shows(server).value?.firstOrNull { it.id == show.id } ?: return
            val channel = current.youtubeChannelId ?: return
            val updated = linkedAudioShow(current.url, channel, address.trim().ifEmpty { null }, current, strictAudio = true)
            save(server, updated, existingOnly = true, reportNew = true)
        }
    }

    suspend fun refresh(server: Server, show: PodcastShow) {
        refreshLock(server, show.id).withLock {
            val current = shows(server).value?.firstOrNull { it.id == show.id } ?: return
            val channel = current.youtubeChannelId
            val updated = if (channel == null) fetchRss(current.url)
            else linkedAudioShow(current.url, channel, current.audioFeed, current)
            save(server, updated, existingOnly = true, reportNew = true)
        }
    }

    private fun refreshLock(server: Server, showId: String) = refreshLocks.getOrPut(key(server, showId)) { Mutex() }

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

    private suspend fun save(server: Server, show: PodcastShow, existingOnly: Boolean = false,
        reportNew: Boolean = false) {
        server.browseCache.entry(subscriptionsKey).update { previous ->
            val shows = previous ?: readShows(server)
            val current = shows.firstOrNull { it.id == show.id }
            if (existingOnly && current == null) return@update shows
            val seen = current?.seenEpisodeIds.orEmpty().toMutableSet()
            current?.episodes?.mapTo(seen, Track::id)
            val sameFeed = current != null && (current.youtubeChannelId == null ||
                current.importedAudioFeed && current.audioFeed == show.audioFeed)
            val additions = if (reportNew && current != null) show.episodes.filter { episode ->
                val sourceWasImported = if (episode.youtubeAudioId != null) current.importedYouTubeUploads else sameFeed
                sourceWasImported && episode.id !in seen
            } else emptyList()
            show.episodes.mapTo(seen, Track::id)
            val updated = show.copy(seenEpisodeIds = seen.toList().takeLast(2048))
            if (current == updated) return@update shows
            subscriptions.edit().putString(key(server, show.id), updated.toJson().toString()).apply()
            if (additions.isNotEmpty()) onNewEpisodes(server, show, additions)
            (shows.filterNot { it.id == show.id } + updated).sortedBy { it.title.lowercase() }
        }
    }

    private fun key(server: Server, id: String) = "${server.key}:$id"

    private suspend fun linkedAudioShow(url: String, channel: String, address: String?, previous: PodcastShow?,
        strictAudio: Boolean = false): PodcastShow = coroutineScope {
        val remoteUploads = async {
            try {
                Result.success(fetchYouTubeUploads(http, channel))
            } catch (failure: IOException) {
                Result.failure(failure)
            }
        }
        val sameFeed = previous?.takeIf { address != null && it.audioFeed?.let(::feedUrl) == feedUrl(address) }
        val feed = if (address == null) null else try {
            fetchRss(address)
        } catch (failure: IOException) {
            if (strictAudio || sameFeed == null) {
                throw ServerException("Couldn’t load the creator’s audio RSS feed. ${failure.userMessage()}")
            }
            null
        }
        val result = remoteUploads.await()
        if (feed == null && previous?.episodes.isNullOrEmpty()) result.getOrThrow()
        val uploads = (result.getOrNull()?.episodes.orEmpty() + previous?.episodes.orEmpty().filter { it.youtubeAudioId != null })
            .distinctBy(Track::id)
        val aliases = previous?.audioEpisodeAliases.orEmpty().toMutableMap()
        val legacyEpisodes = sameFeed?.episodes.orEmpty().filter { it.youtubeVideoId != null || it.youtubeAudioId != null }
        val byEnclosure = legacyEpisodes.groupBy(Track::episodeUrl)
        val byVideo = legacyEpisodes.groupBy { it.youtubeVideoId ?: it.youtubeAudioId }
        val assigned = aliases.values.toMutableSet()
        val rss = feed?.episodes?.map { episode ->
            val legacy = episode.youtubeReference?.let { byVideo[it]?.singleOrNull() }
                ?: byEnclosure[episode.episodeUrl]?.singleOrNull()
            val id = aliases[episode.id] ?: legacy?.id?.takeIf { it != episode.id && assigned.add(it) }
                ?.also { aliases[episode.id] = it }
            if (id == null) episode else episode.copy(id = id)
        } ?: sameFeed?.episodes.orEmpty().filter { it.episodeUrl != null }
        val equivalents = rss.flatMap { listOfNotNull(it.youtubeReference, it.id.removePrefix("yt-").takeIf(::validYouTubeVideoId)) }.toSet()
        val rssTitles = rss.groupingBy { podcastTitle(it.title) }.eachCount()
        val uploadTitles = uploads.groupingBy { podcastTitle(it.title) }.eachCount()
        val additional = uploads.filterNot { upload ->
            val title = podcastTitle(upload.title)
            upload.youtubeAudioId in equivalents || title.isNotEmpty() && rssTitles[title] == 1 && uploadTitles[title] == 1
        }
        val title = feed?.title ?: sameFeed?.title ?: result.getOrNull()?.title ?: previous?.title ?: "YouTube channel"
        PodcastShow(url, title, feed?.cover ?: sameFeed?.cover,
            (rss + additional).distinctBy(Track::id).sortedByDescending(Track::episodePublishedAt),
            youtubeChannelId = channel, audioFeed = feed?.url ?: sameFeed?.audioFeed,
            importedAudioFeed = feed != null || sameFeed?.importedAudioFeed == true, audioEpisodeAliases = aliases,
            importedYouTubeUploads = result.isSuccess || previous?.importedYouTubeUploads == true)
    }

    private fun podcastTitle(title: String) = Normalizer.normalize(title, Normalizer.Form.NFKC)
        .lowercase().replace(titleSeparators, " ").trim()

    private fun feedUrl(address: String): HttpUrl? = podcastUrl(address.trim())?.newBuilder()?.fragment(null)?.build()

    private suspend fun fetchRss(address: String): PodcastShow {
        val url = feedUrl(address) ?: throw IllegalArgumentException("Enter a valid HTTP or HTTPS podcast feed URL.")
        val (base, bytes) = http.readPodcastFeed(url)
        return withContext(Dispatchers.Default) {
            try {
                parseFeed(url, base, bytes)
            } catch (_: XmlPullParserException) {
                throw ServerException("This address did not return a readable podcast RSS feed.")
            }
        }
    }
}

internal suspend fun OkHttpClient.readPodcastFeed(url: HttpUrl): Pair<HttpUrl, ByteArray> =
    newCall(Request.Builder().url(url).header("Accept",
        "application/rss+xml, application/atom+xml, application/xml, text/xml, */*").build()).readResponse { response ->
        val source = response.body?.source() ?: throw ServerException("This feed returned an empty response.")
        if (source.request(MAX_FEED_BYTES + 1)) throw ServerException("This feed is larger than 5 MB.")
        response.request.url to source.readByteArray()
    }

internal fun podcastParser(bytes: ByteArray): XmlPullParser = Xml.newPullParser().apply {
    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
    setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    setInput(bytes.inputStream(), null)
}

private data class RssEpisode(
    val title: String?, val guid: String?, val audio: HttpUrl, val image: String?, val duration: Int, val video: String?,
    val publishedAt: Long,
)

private fun parseFeed(url: HttpUrl, base: HttpUrl, bytes: ByteArray): PodcastShow {
    val xml = podcastParser(bytes)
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
            youtubeReference = episode.video,
            episodePublishedAt = episode.publishedAt,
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
    var video: String? = null
    var publishedAt = 0L
    children {
        when (name) {
            "title" -> title = nextText().trim().take(512).takeIf(String::isNotEmpty)
            "guid" -> guid = nextText().trim().takeIf(String::isNotEmpty)
            "link" -> {
                val href = attribute("href") ?: nextText().trim()
                video = youtubeReference(href) ?: video
            }
            "videoId" -> video = nextText().trim().takeIf(::validYouTubeVideoId) ?: video
            "pubDate" -> {
                val value = nextText().trim()
                publishedAt = runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli() }.getOrDefault(0L)
            }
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
    return audio?.let { RssEpisode(title, guid, it, image, duration, video ?: guid?.let(::youtubeReference), publishedAt) }
}

private fun HttpUrl.media(value: String?): HttpUrl? = value?.trim()?.takeIf(String::isNotEmpty)
    ?.let(::resolve)?.toString()?.let(::podcastUrl)

private fun HttpUrl.artwork(value: String?) = media(value)?.let { "$RSS_ART$it" }

private fun XmlPullParser.attribute(name: String): String? = getAttributeValue(null, name)

internal inline fun XmlPullParser.children(read: XmlPullParser.() -> Unit) {
    val parent = depth
    while (true) {
        when (next()) {
            XmlPullParser.END_DOCUMENT -> return
            XmlPullParser.END_TAG -> if (depth == parent) return
            XmlPullParser.START_TAG -> if (depth == parent + 1) read()
        }
    }
}
