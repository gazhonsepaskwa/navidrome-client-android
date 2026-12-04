package dev.eggplayer.navidrome.data

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val mbidPattern = Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")

internal data class ArtistIdentity(val musicBrainzId: String?)
internal data class ArtistConcert(val title: String, val date: LocalDate, val venue: String?, val url: String)
internal data class ArtistRelease(val title: String, val date: String, val kind: String?, val url: String)
internal data class ArtistReleases(val latest: List<ArtistRelease>, val upcoming: List<ArtistRelease>)
internal data class ArtistArticle(val title: String, val source: String?, val published: LocalDate?, val url: String)

internal class ArtistUpdates(private val http: OkHttpClient) {
    private val musicBrainzGate = Mutex()
    private var lastRequest = 0L

    suspend fun identify(artist: Artist, api: Subsonic): ArtistIdentity {
        val tagged = artist.musicBrainzId?.takeIf(mbidPattern::matches) ?: try {
            api.artistMusicBrainzId(artist.id)?.takeIf(mbidPattern::matches)
        } catch (_: IOException) {
            null
        }
        if (tagged != null) return ArtistIdentity(tagged)
        val name = artist.name.replace("\\", "\\\\").replace("\"", "\\\"")
        val candidates = search("artist", "artist:\"$name\"", 20).optJSONArray("artists")
            .objects { it }.filter { it.optString("name").equals(artist.name, ignoreCase = true) }
        return ArtistIdentity(candidates.singleOrNull()?.text("id")?.takeIf(mbidPattern::matches))
    }

    suspend fun nextConcert(id: String): List<ArtistConcert> {
        val today = LocalDate.now()
        return search("event", "arid:$id AND begin:[$today TO *]", 100).optJSONArray("events")
            .objects { result ->
                val date = result.optJSONObject("life-span")?.text("begin")?.let(::fullDate)
                val title = result.text("name")
                val key = result.text("id")?.takeIf(mbidPattern::matches)
                if (date == null || date < today || title == null || key == null ||
                    result.optBoolean("cancelled") || result.optString("type") !in setOf("Concert", "Festival")) null
                else {
                    val place = result.optJSONArray("relations").objects { it.optJSONObject("place") }.firstOrNull { it != null }
                    val venue = listOfNotNull(place?.text("name"), place?.optJSONObject("area")?.text("name"))
                        .distinct().joinToString(" · ").ifEmpty { null }
                    ArtistConcert(title, date, venue, "https://musicbrainz.org/event/$key")
                }
            }.filterNotNull().sortedBy(ArtistConcert::date).take(1)
    }

    suspend fun releases(id: String): ArtistReleases {
        val today = LocalDate.now()
        suspend fun groups(from: LocalDate, to: String) = search(
            "release-group", "arid:$id AND firstreleasedate:[$from TO $to]", 100,
        ).optJSONArray("release-groups").objects { group ->
            val key = group.text("id")?.takeIf(mbidPattern::matches)
            val date = group.text("first-release-date")
            val title = group.text("title")
            if (key == null || date == null || title == null) null
            else ArtistRelease(title, date, group.text("primary-type"), "https://musicbrainz.org/release-group/$key")
        }.filterNotNull()
        val result = groups(today.minusYears(4), "*")
        val latest = result.filter { sortableDate(it.date)?.let { date -> date <= today } == true }
        val previous = if (latest.isEmpty()) groups(LocalDate.of(1900, 1, 1), today.toString()) else latest
        return ArtistReleases(
            previous.sortedByDescending { sortableDate(it.date) }.take(5),
            result.filter { sortableDate(it.date)?.let { date -> date > today } == true }
                .sortedBy { sortableDate(it.date) }.take(5),
        )
    }

    suspend fun news(name: String): List<ArtistArticle> {
        val country = Locale.getDefault().country.ifBlank { "US" }
        val language = Locale.getDefault().language.ifBlank { "en" }
        val artist = name.take(160).replace('"', ' ')
        val url = "https://news.google.com/rss/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", "\"$artist\" (music OR album OR tour OR concert) when:90d")
            .addQueryParameter("hl", "$language-$country").addQueryParameter("gl", country)
            .addQueryParameter("ceid", "$country:$language").build()
        val (_, bytes) = http.readPodcastFeed(url)
        return withContext(Dispatchers.Default) {
            val xml = podcastParser(bytes)
            if (xml.nextTag() != XmlPullParser.START_TAG || xml.name != "rss") {
                throw ServerException("The news feed did not return a readable response.")
            }
            val articles = mutableListOf<ArtistArticle>()
            xml.children {
                if (this.name == "channel") children {
                    if (this.name == "item" && articles.size < 20) readArticle()?.let(articles::add)
                }
            }
            articles.distinctBy(ArtistArticle::title).sortedByDescending(ArtistArticle::published).take(6)
        }
    }

    private suspend fun search(kind: String, query: String, limit: Int): JSONObject = musicBrainzGate.withLock {
        delay((lastRequest + 1_100L - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        lastRequest = SystemClock.elapsedRealtime()
        val url = "https://musicbrainz.org/ws/2/".toHttpUrl().newBuilder().addPathSegment(kind)
            .addQueryParameter("query", query).addQueryParameter("limit", limit.toString()).addQueryParameter("fmt", "json")
            .build()
        http.newCall(Request.Builder().url(url)
            .header("User-Agent", "EggPlayer/1.3.0 (https://github.com/gazhonsepaskwa/navidrome-client-android)")
            .build()).readResponse { response ->
            JSONObject(response.body?.string() ?: throw ServerException("MusicBrainz returned an empty response."))
        }
    }
}

private fun XmlPullParser.readArticle(): ArtistArticle? {
    var title: String? = null
    var source: String? = null
    var link: String? = null
    var date: LocalDate? = null
    children {
        when (name) {
            "title" -> title = nextText().trim()
            "source" -> source = nextText().trim()
            "link" -> link = podcastUrl(nextText().trim())?.toString()
            "pubDate" -> {
                val dateText = nextText().trim()
                date = runCatching { ZonedDateTime.parse(dateText, DateTimeFormatter.RFC_1123_DATE_TIME).toLocalDate() }.getOrNull()
            }
        }
    }
    val headline = title?.takeIf(String::isNotBlank) ?: return null
    val publisher = source
    val address = link ?: return null
    return ArtistArticle(if (publisher == null) headline else headline.removeSuffix(" - $publisher"),
        publisher, date, address)
}

private fun fullDate(value: String) = runCatching { LocalDate.parse(value) }.getOrNull()

private fun sortableDate(value: String) = fullDate(when (value.length) {
    4 -> "$value-01-01"
    7 -> "$value-01"
    else -> value
})
