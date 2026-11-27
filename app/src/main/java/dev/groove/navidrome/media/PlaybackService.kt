package dev.groove.navidrome.media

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
import dev.groove.navidrome.MainActivity
import dev.groove.navidrome.data.Server
import dev.groove.navidrome.data.Track
import dev.groove.navidrome.groove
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
class PlaybackService : MediaLibraryService(), Player.Listener {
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

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(groove.playbackDataSource()))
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
            groove.settings.preferences.collect { preferences ->
                val pitch = 2.0.pow(preferences.pitchSemitones / 12.0).toFloat()
                val parameters = PlaybackParameters(preferences.speed, pitch)
                if (player.playbackParameters != parameters) player.playbackParameters = parameters
            }
        }
        scope.launch {
            groove.sleepTimer.collectLatest { timer ->
                player.pauseAtEndOfMediaItems = timer == SleepTimer.EndOfTrack
                if (timer is SleepTimer.Deadline) {
                    delay((timer.elapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    expireSleepTimer()
                }
            }
        }
        scope.launch {
            groove.settings.server.collectLatest { server ->
                val previous = activeServer
                if (previous != null && previous.key == server?.key) {
                    activeServer = server
                    return@collectLatest
                }
                if (previous != null) {
                    addListeningTime()
                    submitIfReady()
                    persist()
                    groove.sleepTimer.value = SleepTimer.Off
                }
                activeServer = null
                player.stop()
                player.clearMediaItems()
                activeServer = server
                if (server != null) {
                    groove.offline.loaded.await()
                    val saved = withContext(Dispatchers.IO) { groove.queue.restore(server) }
                    if (saved != null && player.mediaItemCount == 0) {
                        player.shuffleModeEnabled = saved.shuffle
                        player.repeatMode = saved.repeat
                        player.setMediaItems(saved.tracks.map { groove.item(server, it) }, saved.index, saved.position)
                    }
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
            val timer = groove.sleepTimer.value as? SleepTimer.Deadline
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
                    if (SystemClock.elapsedRealtime() - lastSave >= 10_000) persist()
                }
            }
        } else {
            submitIfReady()
            persist()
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
            groove.podcasts.savePosition(server, previous, position)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
            groove.sleepTimer.value == SleepTimer.EndOfTrack) {
            groove.sleepTimer.value = SleepTimer.Off
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        autoplay?.cancel()
        if (playbackState != Player.STATE_ENDED) return
        addListeningTime()
        submitIfReady()
        if (startedAt != 0L) activeServer?.let { server ->
            activeTrack?.takeIf { it.isEpisode }?.let { groove.podcasts.savePosition(server, it, -1L) }
        }
        // Replaying the last item can seek to its start without a media-item transition.
        resetListeningTime()
        if (groove.sleepTimer.value == SleepTimer.EndOfTrack) {
            expireSleepTimer()
            return
        }
        if (!player.playWhenReady || !groove.settings.preferences.value.autoplay) return
        val server = activeServer ?: return
        val ended = player.currentMediaItem ?: return
        val seed = ended.track() ?: return
        if (seed.isEpisode) return
        val known = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track()?.id }.toSet()
        autoplay = scope.launch {
            val followUp = try {
                groove.api(server).radio(seed, known)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                return@launch
            }
            if (followUp.isEmpty() || player.playbackState != Player.STATE_ENDED ||
                !player.playWhenReady || !groove.settings.preferences.value.autoplay ||
                activeServer?.key != server.key || player.currentMediaItem != ended) return@launch
            val next = player.mediaItemCount
            player.addMediaItems(followUp.map { groove.item(server, it) })
            player.seekToDefaultPosition(next)
            player.prepare()
        }
    }

    private fun expireSleepTimer() {
        player.pause()
        groove.sleepTimer.value = SleepTimer.Off
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) updateListeningDuration()
        if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED)) persist()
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
            if (track.episodeUrl == null) activeServer?.let { groove.history.record(it, track, startedAt) }
        }
        if (track.episodeUrl != null) return
        if (announced || !groove.settings.preferences.value.scrobble) return
        val server = activeServer ?: return
        val time = startedAt
        announced = true
        scope.launch {
            try {
                groove.api(server).scrobble(track.id, time, submission = false)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            }
        }
    }

    private fun submitIfReady() {
        val track = activeTrack ?: return
        if (track.episodeUrl != null) return
        val durationMs = if (track.duration > 0) track.duration * 1000L else fallbackDurationMs
        val heardHalf = durationMs > 0L && playedMediaMs >= durationMs / 2.0
        if (scrobbled || startedAt == 0L || (!heardHalf && playedMs < 240_000L) ||
            !groove.settings.preferences.value.scrobble) return
        val server = activeServer ?: return
        groove.scrobbles.submit(server, track, startedAt)
        scrobbled = true
    }

    private fun persist() {
        val server = activeServer ?: return
        val episode = activeTrack?.takeIf {
            startedAt != 0L && it.isEpisode && player.currentMediaItem?.mediaId == "track:${it.id}"
        }
        if (episode != null) groove.podcasts.savePosition(server, episode, player.currentPosition.coerceAtLeast(0L))
        val tracks = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        groove.queue.save(server, SavedQueue(tracks, player.currentMediaItemIndex, player.currentPosition,
            player.shuffleModeEnabled, player.repeatMode))
        lastSave = SystemClock.elapsedRealtime()
    }

    override fun onDestroy() {
        addListeningTime()
        submitIfReady()
        persist()
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }
}
