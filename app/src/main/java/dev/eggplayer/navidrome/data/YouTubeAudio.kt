package dev.eggplayer.navidrome.data

import android.os.SystemClock
import android.util.LruCache
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

internal const val DEFAULT_YOUTUBE_AUDIO_RESOLVER = "https://yt.chocolatemoo53.com"
internal const val YOUTUBE_AUDIO_HOST = "youtube-audio.eggplayer.invalid"

internal fun youtubeAudioAddress(id: String): HttpUrl = HttpUrl.Builder()
    .scheme("https").host(YOUTUBE_AUDIO_HOST).addPathSegment(id).build()

internal fun youtubeResolverUrl(address: String): HttpUrl? = podcastUrl(address.trim())?.takeIf {
    it.host != YOUTUBE_AUDIO_HOST && it.query == null && it.fragment == null
}

internal class YouTubeAudioException(message: String) : IOException(message)

internal class YouTubeAudio(private val http: OkHttpClient, private val resolverAddress: () -> String?) : Interceptor {
    private data class AudioStream(val url: HttpUrl, val expiry: Long)

    private val streams = LruCache<Pair<HttpUrl, String>, AudioStream>(48)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val id = request.url.pathSegments.singleOrNull()?.takeIf(::validYouTubeVideoId)
            ?: throw YouTubeAudioException("This upload has an invalid YouTube ID.")
        val custom = resolverAddress()
        val resolver = youtubeResolverUrl(custom ?: DEFAULT_YOUTUBE_AUDIO_RESOLVER)
            ?: throw YouTubeAudioException("Enter a valid YouTube audio resolver URL in Settings.")
        val key = resolver to id
        fun open() = chain.proceed(request.newBuilder().url(resolve(key, custom != null)).build())
        val response = open()
        val audio = if (response.code in listOf(403, 410)) {
            response.close()
            streams.remove(key)
            open()
        } else response
        if (audio.header("Content-Type").orEmpty().startsWith("video/", ignoreCase = true)) {
            audio.close()
            throw YouTubeAudioException("The resolver returned video instead of audio.")
        }
        // Keep expiring URLs out of Media3's cached redirect metadata.
        return audio.newBuilder().request(request).build()
    }

    private fun resolve(key: Pair<HttpUrl, String>, allowLocalStream: Boolean): HttpUrl {
        streams.get(key)?.takeIf { it.expiry > SystemClock.elapsedRealtime() }?.let { return it.url }
        val (resolver, id) = key
        val endpoint = resolver.newBuilder().addPathSegments("api/v1/videos").addPathSegment(id).build()
        val payload = try {
            http.newCall(Request.Builder().url(endpoint).header("Accept", "application/json").build()).execute().use { response ->
                if (!response.isSuccessful) throw YouTubeAudioException("The YouTube audio resolver returned HTTP ${response.code}.")
                val source = response.body?.source() ?: throw YouTubeAudioException("The YouTube audio resolver returned an empty response.")
                if (source.request(2_000_001L)) throw YouTubeAudioException("The YouTube audio resolver response is too large.")
                JSONObject(source.readUtf8())
            }
        } catch (failure: YouTubeAudioException) {
            throw failure
        } catch (_: IOException) {
            throw YouTubeAudioException("Couldn’t reach the YouTube audio resolver. Check its address in Settings.")
        } catch (_: org.json.JSONException) {
            throw YouTubeAudioException("The YouTube audio resolver returned an unreadable response.")
        }
        if (payload.optBoolean("paid") || payload.optBoolean("premium") || payload.optBoolean("isUpcoming")) {
            throw YouTubeAudioException("This upload has no public audio stream.")
        }
        val stream = payload.optJSONArray("adaptiveFormats").objects { format ->
            val type = format.optString("type").substringBefore(';')
            val url = format.text("url")?.let(resolver::resolve)?.toString()?.let(::podcastUrl)
            if (type !in listOf("audio/mp4", "audio/webm") || url == null) null
            else if (url.isHttps && (url.host == "googlevideo.com" || url.host.endsWith(".googlevideo.com")) ||
                allowLocalStream && url.scheme == resolver.scheme && url.host == resolver.host && url.port == resolver.port) {
                Triple(url, type == "audio/mp4", format.optInt("bitrate"))
            } else null
        }.filterNotNull().maxWithOrNull(compareBy<Triple<HttpUrl, Boolean, Int>> { it.second }.thenBy { it.third })?.first
            ?: throw YouTubeAudioException("This upload has no audio stream available from the resolver.")
        val remaining = stream.queryParameter("expire")?.toLongOrNull()?.let { it * 1000L - System.currentTimeMillis() - 30_000L }
        streams.put(key, AudioStream(stream, SystemClock.elapsedRealtime() + (remaining ?: 90_000L).coerceIn(0L, 90_000L)))
        return stream
    }
}
