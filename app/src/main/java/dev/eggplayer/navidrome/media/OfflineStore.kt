package dev.eggplayer.navidrome.media

import android.app.Notification
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.PlatformScheduler
import androidx.media3.exoplayer.scheduler.Requirements
import dev.eggplayer.navidrome.AppGraph
import dev.eggplayer.navidrome.InstalledData
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
data class SavedTrack(val account: String, val track: Track, val state: Int, val id: String, val savedAt: Long) {
    val complete get() = state == Download.STATE_COMPLETED
}

data class TransferProgress(val fraction: Float?, val bytes: Long)

@OptIn(UnstableApi::class)
class OfflineStore(private val graph: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _entries = MutableStateFlow<Map<String, SavedTrack>>(emptyMap())
    val entries = _entries.asStateFlow()
    val loaded = CompletableDeferred<Unit>()
    private val revision = MutableStateFlow(0)
    val manager = DownloadManager(
        graph.context, graph.database, graph.offlineCache, graph.upstream, Executors.newFixedThreadPool(2)
    ).apply {
        maxParallelDownloads = 2
        requirements = requirementsFor(graph.settings.preferences.value.wifiOnly)
        addListener(object : DownloadManager.Listener {
            override fun onInitialized(downloadManager: DownloadManager) { revision.value += 1 }

            override fun onDownloadChanged(manager: DownloadManager, download: Download, error: Exception?) {
                revision.value += 1
            }

            override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
                revision.value += 1
            }
        })
    }

    init {
        scope.launch {
            revision.collectLatest {
                _entries.value = withContext(Dispatchers.IO) {
                    runCatching {
                        buildMap {
                            manager.downloadIndex.getDownloads().use { cursor ->
                                while (cursor.moveToNext()) {
                                    val download = cursor.download
                                    val metadata = runCatching { JSONObject(download.request.data.decodeToString()) }.getOrNull()
                                        ?: continue
                                    val track = runCatching { Track.from(metadata.getJSONObject("track")) }.getOrNull()
                                        ?: continue
                                    val id = download.request.id
                                    put(id, SavedTrack(metadata.optString("account"), track, download.state, id, download.startTimeMs))
                                }
                            }
                        }
                    }.getOrDefault(emptyMap())
                }
                loaded.complete(Unit)
            }
        }
        scope.launch {
            graph.settings.preferences.collect { manager.requirements = requirementsFor(it.wifiOnly) }
        }
    }

    fun isComplete(server: Server, track: Track) = entries.value[id(server, track)]?.complete == true

    fun progress(server: Server): Map<String, TransferProgress> =
        manager.currentDownloads.filter { it.request.id.startsWith("${server.key}:") && it.state == Download.STATE_DOWNLOADING }
            .associate { it.request.id to TransferProgress(
                it.percentDownloaded.takeIf { percent -> percent in 0f..100f }?.div(100f), it.bytesDownloaded
            ) }

    fun add(server: Server, tracks: List<Track>) {
        val missing = tracks.distinctBy(Track::id).filter { it.canDownload && !isComplete(server, it) }
        if (missing.isEmpty()) return
        DownloadService.startForeground(graph.context, OfflineService::class.java)
        missing.forEach { track ->
            val url = graph.audioUrl(server, track, download = true)
            val metadata = JSONObject().put("account", server.key).put("track", track.toJson())
            val request = DownloadRequest.Builder(id(server, track), Uri.parse(url.toString()))
                .setMimeType(MimeTypes.AUDIO_UNKNOWN)
                .setCustomCacheKey(graph.episodeCacheKey(server, track))
                .setData(metadata.toString().toByteArray())
                .build()
            manager.addDownload(request)
        }
    }

    suspend fun resumePending(server: Server) {
        loaded.await()
        if (graph.settings.server.value?.key == server.key && entries.value.values.any {
                it.account == server.key && it.state in setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)
            }) {
            DownloadService.startForeground(graph.context, OfflineService::class.java)
        }
    }

    fun remove(server: Server, track: Track) {
        DownloadService.sendRemoveDownload(graph.context, OfflineService::class.java, id(server, track), true)
    }

    fun serverChanged(previous: Server?, current: Server?) {
        if (previous?.key == current?.key) return
        entries.value.values.filter { !it.complete && (it.account == previous?.key || it.account == current?.key) }
            .forEach {
                val stopReason = if (it.account == current?.key) Download.STOP_REASON_NONE else 1
                DownloadService.sendSetStopReason(graph.context, OfflineService::class.java, it.id, stopReason, true)
            }
    }

    private fun id(server: Server, track: Track) = "${server.key}:${track.id}"

    private fun requirementsFor(wifi: Boolean) =
        Requirements(if (wifi) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)
}

@OptIn(UnstableApi::class)
class OfflineService : DownloadService(230, 1_000L, CHANNEL, R.string.downloads_channel, 0) {
    override fun getDownloadManager() = appGraph.offline.manager
    override fun getScheduler() = if (android.os.Build.VERSION.SDK_INT < 31) PlatformScheduler(this, 231) else null

    override fun getForegroundNotification(downloads: List<Download>, notMetRequirements: Int): Notification =
        DownloadNotificationHelper(this, CHANNEL).buildProgressNotification(
            this, R.drawable.ic_download_status, null, null, downloads, notMetRequirements
        )

    companion object { const val CHANNEL = InstalledData.DOWNLOAD_CHANNEL }
}
