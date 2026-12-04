package dev.eggplayer.navidrome

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.eggplayer.navidrome.data.ArtistUpdates
import dev.eggplayer.navidrome.data.ListeningHistory
import dev.eggplayer.navidrome.data.LyricsSearch
import dev.eggplayer.navidrome.data.LyricsStore
import dev.eggplayer.navidrome.data.MediaAddress
import dev.eggplayer.navidrome.data.NetworkStatus
import dev.eggplayer.navidrome.data.OfflineCatalog
import dev.eggplayer.navidrome.data.PlaybackSync
import dev.eggplayer.navidrome.data.PodcastStore
import dev.eggplayer.navidrome.data.PodcastNotifications
import dev.eggplayer.navidrome.data.ScrobbleQueue
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Settings
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.data.YOUTUBE_AUDIO_HOST
import dev.eggplayer.navidrome.data.YouTubeAudio
import dev.eggplayer.navidrome.data.podcastArtwork
import dev.eggplayer.navidrome.data.podcastUrl
import dev.eggplayer.navidrome.data.youtubeAudioAddress
import dev.eggplayer.navidrome.media.CoverProvider
import dev.eggplayer.navidrome.media.OfflineStore
import dev.eggplayer.navidrome.media.QueueStore
import dev.eggplayer.navidrome.media.SleepTimer
import dev.eggplayer.navidrome.media.trackMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class EggPlayerApplication : Application(), ImageLoaderFactory {
    val graph by lazy { AppGraph(this) }

    override fun newImageLoader() = ImageLoader.Builder(this)
        .callFactory { graph.mediaCalls }
        .crossfade(false)
        .respectCacheHeaders(false)
        .build()
}

val Context.appGraph get() = (applicationContext as EggPlayerApplication).graph

@OptIn(UnstableApi::class)
class AppGraph(val context: Context) {
    val settings = Settings(context)
    internal val network by lazy { NetworkStatus(context) }
    internal val catalog by lazy { OfflineCatalog(context) }
    val queue = QueueStore(context)
    val history = ListeningHistory(context)
    val scrobbles by lazy { ScrobbleQueue(context) }
    internal val playbackSync by lazy { PlaybackSync(context) }
    internal val refreshSharedQueue = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val sleepTimer = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host != MediaAddress.HOST) {
                chain.proceed(request)
            } else {
                val url = MediaAddress.resolve(request.url, settings.server.value)
                val response = chain.proceed(request.newBuilder().url(url).build())
                val mime = response.header("Content-Type").orEmpty().substringBefore(';').trim()
                if (response.isSuccessful && (mime == "application/json" || mime == "text/html" ||
                        mime == "application/xml" || mime == "text/xml")) {
                    response.close()
                    throw IOException("The server did not return a media file.")
                }
                // Keep authenticated URLs out of response metadata exposed to clients.
                response.newBuilder().request(request).build()
            }
        }.build()
    private val publicHttp by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
    internal val artistUpdates by lazy { ArtistUpdates(publicHttp) }
    internal val lyricsSearch by lazy { LyricsSearch(publicHttp) }
    internal val lyricsStore by lazy { LyricsStore(context) }
    val podcasts by lazy {
        val main = ContextCompat.getMainExecutor(context)
        PodcastStore(context, publicHttp) { server, show, episodes ->
            main.execute {
                if (settings.server.value === server && settings.preferences.value.podcastAlertsEnabled) {
                    PodcastNotifications.post(context, server, show, episodes)
                }
            }
        }
    }
    private val youtubeHttp by lazy {
        publicHttp.newBuilder().addInterceptor(YouTubeAudio(publicHttp) { settings.preferences.value.youtubeAudioResolver }).build()
    }
    val mediaCalls = Call.Factory { request ->
        val client = when (request.url.host) {
            MediaAddress.HOST -> http
            YOUTUBE_AUDIO_HOST -> youtubeHttp
            else -> publicHttp
        }
        client.newCall(request)
    }
    val upstream by lazy { OkHttpDataSource.Factory(mediaCalls).setUserAgent("EggPlayer/1.2") }
    val database by lazy { StandaloneDatabaseProvider(context) }
    val offlineCache by lazy { SimpleCache(File(context.filesDir, "downloads"), NoOpCacheEvictor(), database) }
    private val streamCache by lazy {
        SimpleCache(File(context.cacheDir, "streams"), LeastRecentlyUsedCacheEvictor(128L * 1024 * 1024), database)
    }
    val offline by lazy { OfflineStore(this) }

    fun api(server: Server = requireNotNull(settings.server.value) { "Connect your Navidrome server first." }) =
        Subsonic(server, http, catalog, network)

    internal fun isOnline(server: Server) = network.connected.value && server.reachable.value

    fun artwork(server: Server, cover: String?, size: Int): String? =
        cover?.let { (podcastArtwork(it) ?: MediaAddress.url(server, "cover", it, size)).toString() }

    fun audioUrl(server: Server, track: Track, download: Boolean) = track.episodeUrl?.let(::podcastUrl)
        ?: track.youtubeAudioId?.let(::youtubeAudioAddress)
        ?: if (download) MediaAddress.url(server, "download", track.id)
        else MediaAddress.url(server, "stream", track.id, settings.preferences.value.quality.kbps)

    fun episodeCacheKey(server: Server, track: Track): String? = when {
        track.youtubeAudioId != null -> "${server.key}:youtube:${track.youtubeAudioId}"
        track.episodeUrl != null -> "${server.key}:${track.id}"
        else -> null
    }

    fun trackArtwork(server: Server, track: Track): Uri? = track.cover?.let { cover ->
        if (track.onNavidrome) CoverProvider.uri(context, server, cover)
        else podcastArtwork(cover)?.let { Uri.parse(it.toString()) }
    }

    fun playbackDataSource() = CacheDataSource.Factory()
        .setCache(offlineCache)
        .setCacheWriteDataSinkFactory(null)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        .setUpstreamDataSourceFactory(
            CacheDataSource.Factory().setCache(streamCache)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .setUpstreamDataSourceFactory(upstream)
        )

    fun item(server: Server, track: Track): MediaItem {
        val downloaded = offline.isComplete(server, track)
        return MediaItem.Builder()
            .setMediaId("track:${track.id}")
            .setUri(Uri.parse(audioUrl(server, track, downloaded).toString()))
            .setCustomCacheKey(episodeCacheKey(server, track))
            .setMediaMetadata(trackMetadata(track, trackArtwork(server, track)))
            .build()
    }
}
