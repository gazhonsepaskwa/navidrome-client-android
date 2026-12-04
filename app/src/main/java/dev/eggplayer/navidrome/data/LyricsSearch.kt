package dev.eggplayer.navidrome.data

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal class LyricsSearch(private val http: OkHttpClient) {
    private val gate = Mutex()
    private var lastRequest = 0L
    private var retryAt = 0L

    suspend fun find(track: Track, durationMs: Long): Lyrics? = gate.withLock {
        if (SystemClock.elapsedRealtime() < retryAt) throw rateLimitError()
        delay((lastRequest + 300 - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        lastRequest = SystemClock.elapsedRealtime()
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", track.title)
            .addQueryParameter("artist_name", track.artist)
            .build()
        val request = Request.Builder().url(url)
            .header("User-Agent", "EggPlayer/1.3.6 (https://github.com/gazhonsepaskwa/navidrome-client-android)")
            .build()
        var retryDelay = 0L
        try {
            http.newCall(request).readResponse(httpError = { response ->
                if (response.code == 429) {
                    retryDelay = response.header("Retry-After")?.let(::retryMillis) ?: 0L
                    rateLimitError()
                } else ServerException("Lyrics search failed (HTTP ${response.code}).", httpStatus = response.code)
            }) { response -> selectLyrics(response.body?.string().orEmpty(), track, durationMs) }
        } catch (failure: IOException) {
            if (failure is ServerException) throw failure
            throw ServerException("Couldn’t reach LRCLIB. Check your connection and try again.")
        } finally {
            if (retryDelay > 0L) retryAt = SystemClock.elapsedRealtime() + retryDelay
        }
    }

    private fun rateLimitError() = ServerException("Lyrics search is busy. Try again later.", httpStatus = 429)
}

private fun retryMillis(header: String): Long = header.toIntOrNull()?.coerceAtLeast(0)?.times(1000L)
    ?: runCatching {
        (ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() -
            System.currentTimeMillis()).coerceAtLeast(0L)
    }.getOrDefault(0L)

private data class LyricsMatch(val lyrics: Lyrics, val albumMatch: Boolean, val durationDifference: Double)

internal fun selectLyrics(response: String, track: Track, durationMs: Long): Lyrics? {
    val records = try {
        JSONArray(response)
    } catch (_: JSONException) {
        throw ServerException("Lyrics search returned an unreadable response.")
    }
    val title = matchingName(track.title)
    val artist = matchingName(track.artist)
    if (title.isEmpty() || artist.isEmpty()) return null
    val album = matchingName(track.album)
    val duration = if (track.duration > 0) track.duration.toDouble() else durationMs / 1000.0
    return records.objects { result ->
        if (result.optBoolean("instrumental") || matchingName(result.optString("trackName")) != title ||
            matchingName(result.optString("artistName")) != artist) return@objects null
        val received = result.optDouble("duration", 0.0)
        val difference = if (duration > 0 && received > 0) abs(duration - received) else 0.0
        if (difference > 5) return@objects null
        val synced = result.text("syncedLyrics")?.let(::parseLyrics)?.takeIf { it.synced }
        val lyrics = synced ?: result.text("plainLyrics")?.let(::parseLyrics) ?: return@objects null
        if (lyrics.lines.isEmpty()) return@objects null
        LyricsMatch(lyrics, album.isNotEmpty() && matchingName(result.optString("albumName")) == album, difference)
    }.filterNotNull().minWithOrNull(
        compareByDescending<LyricsMatch> { it.lyrics.synced }.thenByDescending { it.albumMatch }.thenBy { it.durationDifference },
    )?.lyrics
}

private val nameSeparators = Regex("""[^\p{L}\p{M}\p{N}]+""")

private fun matchingName(value: String): String =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKC).replace(nameSeparators, "")
