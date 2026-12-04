package dev.eggplayer.navidrome.media

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import dev.eggplayer.navidrome.MainActivity
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.pow

@OptIn(UnstableApi::class)
open class PlaybackService : MediaLibraryService(), Player.Listener {
    private data class QueuePosition(val ids: List<String>, val index: Int, val position: Long)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var session: MediaLibrarySession
    private var activeServer: Server? = null
    private var ticker: Job? = null
    private var autoplay: Job? = null
    private var activeTrack: Track? = null
    private var startedAt = 0L
    private var playedMs = 0L
    private var playedMediaMs = 0.0
    private var playbackSpeed = 1f
    private var fallbackDurationMs = 0L
    private var resumedAt = 0L
    private var lastSave = 0L
    private var announced = false
    private var scrobbled = false
    private var applyingQueue = false
    private var localQueue = QueuePosition(emptyList(), 0, 0)
    private var lastRemoteWrite = localQueue
    private var lastRemoteWriteAt = 0L
    private var queueCanSync = true
    private var queueRevision = 0
    private val syncedBookmarks = mutableMapOf<String, Long>()

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(appGraph.playbackDataSource()))
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(this)
        val activity = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        session = MediaLibrarySession.Builder(this, player, CarLibrary(this, scope))
            .setSessionActivity(activity).build()

        scope.launch {
            appGraph.settings.preferences.collect { preferences ->
                val pitch = 2.0.pow(preferences.pitchSemitones / 12.0).toFloat()
                val parameters = PlaybackParameters(preferences.speed, pitch)
                if (player.playbackParameters != parameters) player.playbackParameters = parameters
            }
        }
        scope.launch {
            appGraph.sleepTimer.collectLatest { timer ->
                player.pauseAtEndOfMediaItems = timer == SleepTimer.EndOfTrack
                if (timer is SleepTimer.Deadline) {
                    delay((timer.elapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    expireSleepTimer()
                }
            }
        }
        scope.launch { appGraph.refreshSharedQueue.collectLatest { loadSharedQueue() } }
        scope.launch {
            appGraph.settings.server.collectLatest { server ->
                val previous = activeServer
                if (previous != null && previous.key == server?.key) {
                    activeServer = server
                    return@collectLatest
                }
                if (previous != null) {
                    addListeningTime()
                    submitIfReady()
                    persist(publishProgress = true)
                    appGraph.sleepTimer.value = SleepTimer.Off
                }
                activeServer = null
                player.stop()
                player.clearMediaItems()
                activeServer = server
                syncedBookmarks.clear()
                localQueue = QueuePosition(emptyList(), 0, 0)
                lastRemoteWrite = localQueue
                queueCanSync = true
                lastRemoteWriteAt = 0L
                if (server != null) {
                    appGraph.playbackSync.resumePending(server)
                    appGraph.offline.loaded.await()
                    val saved = withContext(Dispatchers.IO) { appGraph.queue.restore(server) }
                    if (saved != null && player.mediaItemCount == 0) {
                        player.shuffleModeEnabled = saved.shuffle
                        player.repeatMode = saved.repeat
                        applyQueue(server, saved.tracks, saved.index, saved.position)
                    }
                    appGraph.refreshSharedQueue.tryEmit(Unit)
                }
                session.notifyChildrenChanged(CarLibrary.ROOT, if (server == null) 0 else CarLibrary.ROOT_CHILDREN, null)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session.takeIf { CarLibrary.isAllowed(this, session, controllerInfo) }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        addListeningTime()
        submitIfReady()
        activeTrack = mediaItem?.track()
        resetListeningTime()
        if (player.isPlaying) announce()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        addListeningTime()
        ticker?.cancel()
        if (isPlaying) {
            val timer = appGraph.sleepTimer.value as? SleepTimer.Deadline
            if (timer != null && timer.elapsedMs <= SystemClock.elapsedRealtime()) {
                expireSleepTimer()
                return
            }
            announce()
            ticker = scope.launch {
                while (true) {
                    delay(2_000)
                    addListeningTime()
                    submitIfReady()
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSave >= 10_000) persist(publishProgress = now - lastRemoteWriteAt >= 30_000)
                }
            }
        } else {
            submitIfReady()
            persist(publishProgress = true)
        }
    }

    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
        addListeningTime()
        playbackSpeed = playbackParameters.speed
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val server = activeServer ?: return
        val previous = activeTrack?.takeIf { it.isEpisode } ?: return
        if (startedAt == 0L || oldPosition.mediaItem?.mediaId != "track:${previous.id}") return
        val completed = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        if (completed || oldPosition.mediaItem != newPosition.mediaItem) {
            val position = if (completed) -1L else oldPosition.positionMs.coerceAtLeast(0L)
            recordEpisode(server, previous, position, publish = true)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
            appGraph.sleepTimer.value == SleepTimer.EndOfTrack) {
            appGraph.sleepTimer.value = SleepTimer.Off
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        autoplay?.cancel()
        if (playbackState != Player.STATE_ENDED) return
        addListeningTime()
        submitIfReady()
        if (startedAt != 0L) activeServer?.let { server ->
            activeTrack?.takeIf { it.isEpisode }?.let { recordEpisode(server, it, -1L, publish = true) }
        }
        // Replaying the last item can seek to its start without a media-item transition.
        resetListeningTime()
        if (appGraph.sleepTimer.value == SleepTimer.EndOfTrack) {
            expireSleepTimer()
            return
        }
        if (!player.playWhenReady || !appGraph.settings.preferences.value.autoplay) return
        val server = activeServer ?: return
        val ended = player.currentMediaItem ?: return
        val seed = ended.track() ?: return
        if (seed.isEpisode) return
        val known = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track()?.id }.toSet()
        autoplay = scope.launch {
            val followUp = try {
                appGraph.api(server).radio(seed, known)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                return@launch
            }
            if (followUp.isEmpty() || player.playbackState != Player.STATE_ENDED ||
                !player.playWhenReady || !appGraph.settings.preferences.value.autoplay ||
                activeServer?.key != server.key || player.currentMediaItem != ended) return@launch
            val next = player.mediaItemCount
            player.addMediaItems(followUp.map { appGraph.item(server, it) })
            player.seekToDefaultPosition(next)
            player.prepare()
        }
    }

    private fun expireSleepTimer() {
        player.pause()
        appGraph.sleepTimer.value = SleepTimer.Off
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) updateListeningDuration()
        if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) {
            persist(publishProgress = events.contains(Player.EVENT_POSITION_DISCONTINUITY))
        }
    }

    private fun addListeningTime() {
        val now = SystemClock.elapsedRealtime()
        if (resumedAt != 0L) {
            val elapsedMs = now - resumedAt
            playedMs += elapsedMs
            playedMediaMs += elapsedMs * playbackSpeed.toDouble()
        }
        resumedAt = if (player.isPlaying) now else 0L
    }

    private fun resetListeningTime() {
        playedMs = 0L
        playedMediaMs = 0.0
        startedAt = 0L
        fallbackDurationMs = 0L
        announced = false
        scrobbled = false
        resumedAt = if (player.isPlaying) SystemClock.elapsedRealtime() else 0L
    }

    private fun updateListeningDuration() {
        if (fallbackDurationMs == 0L && activeTrack?.duration == 0) {
            fallbackDurationMs = player.duration.coerceAtLeast(0L)
        }
    }

    private fun announce() {
        val track = activeTrack ?: return
        updateListeningDuration()
        if (startedAt == 0L) {
            startedAt = System.currentTimeMillis()
            if (track.onNavidrome) activeServer?.let { appGraph.history.record(it, track, startedAt) }
        }
        if (!track.onNavidrome) return
        if (announced || !appGraph.settings.preferences.value.scrobble) return
        val server = activeServer ?: return
        val time = startedAt
        announced = true
        scope.launch {
            try {
                appGraph.api(server).scrobble(track.id, time, submission = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }

    private fun submitIfReady() {
        val track = activeTrack ?: return
        if (!track.onNavidrome) return
        val durationMs = if (track.duration > 0) track.duration * 1000L else fallbackDurationMs
        val heardHalf = durationMs > 0L && playedMediaMs >= durationMs / 2.0
        if (scrobbled || startedAt == 0L || (!heardHalf && playedMs < 240_000L) ||
            !appGraph.settings.preferences.value.scrobble) return
        val server = activeServer ?: return
        appGraph.scrobbles.submit(server, track, startedAt)
        scrobbled = true
    }

    private fun recordEpisode(server: Server, episode: Track, position: Long, publish: Boolean) {
        appGraph.podcasts.savePosition(server, episode, position)
        if (publish && episode.onNavidrome && syncedBookmarks[episode.id] != position) {
            appGraph.playbackSync.writeBookmark(server, episode, position, episode.duration * 1000L)
            syncedBookmarks[episode.id] = position
        }
    }

    private fun persist(publishProgress: Boolean = false) {
        val server = activeServer ?: return
        val episode = activeTrack?.takeIf {
            startedAt != 0L && it.isEpisode && player.currentMediaItem?.mediaId == "track:${it.id}"
        }
        if (episode != null) recordEpisode(server, episode, player.currentPosition.coerceAtLeast(0L), publishProgress)
        val tracks = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        appGraph.queue.save(server, SavedQueue(tracks, player.currentMediaItemIndex, player.currentPosition,
            player.shuffleModeEnabled, player.repeatMode))
        val now = SystemClock.elapsedRealtime()
        lastSave = now
        val previous = localQueue
        val current = QueuePosition(tracks.map(Track::id), player.currentMediaItemIndex.coerceAtLeast(0),
            player.currentPosition.coerceAtLeast(0L))
        val changed = current.ids != previous.ids || current.index != previous.index
        val wasShareable = queueCanSync
        queueCanSync = tracks.size == player.mediaItemCount && tracks.all(Track::onNavidrome)
        localQueue = current
        if (current != previous) queueRevision++
        if (!applyingQueue && queueCanSync && (current.ids.isNotEmpty() || wasShareable && previous.ids.isNotEmpty()) &&
            (changed || publishProgress) && current != lastRemoteWrite) {
            appGraph.playbackSync.writeQueue(server, current.ids, current.index, current.position)
            lastRemoteWrite = current
            lastRemoteWriteAt = now
        }
    }

    private fun applyQueue(server: Server, tracks: List<Track>, index: Int, position: Long) {
        applyingQueue = true
        try {
            if (tracks.isEmpty()) player.clearMediaItems()
            else player.setMediaItems(tracks.map { appGraph.item(server, it) }, index, position)
            localQueue = QueuePosition(tracks.map(Track::id), index, position)
            lastRemoteWrite = localQueue
            queueCanSync = tracks.all(Track::onNavidrome)
        } finally { applyingQueue = false }
    }

    private suspend fun loadSharedQueue() {
        val server = activeServer ?: return
        val sync = appGraph.playbackSync
        if (player.playWhenReady || !queueCanSync || sync.queuePending(server)) return
        val revision = queueRevision
        val remote = try {
            appGraph.api(server).playQueue()
        } catch (_: java.io.IOException) {
            return
        }
        if (activeServer !== server || player.playWhenReady || queueRevision != revision || sync.queuePending(server)) return
        if (remote.tracks.isNotEmpty() || sync.knowsQueue(server)) {
            sync.recordRemoteQueue(server)
            val target = QueuePosition(remote.tracks.map(Track::id), remote.index, remote.position)
            if (target != localQueue) applyQueue(server, remote.tracks, remote.index, remote.position)
        } else if (localQueue.ids.isNotEmpty()) {
            sync.writeQueue(server, localQueue.ids, localQueue.index, localQueue.position)
        }
    }

    override fun onDestroy() {
        addListeningTime()
        submitIfReady()
        persist(publishProgress = true)
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }
}
