package dev.eggplayer.navidrome.ui

import android.app.Application
import android.content.ComponentName
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Preferences
import dev.eggplayer.navidrome.data.PodcastNotifications
import dev.eggplayer.navidrome.data.ListeningStats
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.Subsonic
import dev.eggplayer.navidrome.data.Track
import dev.eggplayer.navidrome.data.listeningStats
import dev.eggplayer.navidrome.data.userMessage
import dev.eggplayer.navidrome.appGraph
import dev.eggplayer.navidrome.media.SleepTimer
import dev.eggplayer.navidrome.media.track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class Playback(
    val queue: List<Track> = emptyList(),
    val index: Int = 0,
    val playing: Boolean = false,
    val playWhenReady: Boolean = false,
    val buffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val duration: Long = 0,
    val position: Long = 0,
    val hasNext: Boolean = false,
) {
    val current get() = queue.getOrNull(index)
}

sealed interface CatalogScan {
    data object Idle : CatalogScan
    data class Running(val scanned: Int) : CatalogScan
    data class Ready(val stats: ListeningStats) : CatalogScan
    data class Failed(val message: String) : CatalogScan
}

@OptIn(UnstableApi::class)
class EggPlayerModel(app: Application) : AndroidViewModel(app), Player.Listener {
    val graph = app.appGraph
    val preferences = graph.settings.preferences
    val server = graph.settings.server
    val downloads = graph.offline.entries
    val history = graph.history
    val sleepTimer = graph.sleepTimer.asStateFlow()
    private val _catalogScan = MutableStateFlow<CatalogScan>(CatalogScan.Idle)
    val catalogScan = _catalogScan.asStateFlow()
    private var scanJob: Job? = null
    private val _playback = MutableStateFlow(Playback())
    val playback = _playback.asStateFlow()
    private val alerts = Channel<String>(Channel.BUFFERED)
    val messages = alerts.receiveAsFlow()
    private val _podcastDestination = MutableStateFlow<Pair<String, String>?>(null)
    val podcastDestination = _podcastDestination.asStateFlow()
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()
    private val _stars = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val stars = _stars.asStateFlow()
    private val _connecting = MutableStateFlow(false)
    val connecting = _connecting.asStateFlow()
    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError = _connectionError.asStateFlow()
    private val token = SessionToken(app, ComponentName(app, "${app.packageName}.media.PlaybackService"))
    private val controllerFuture = MediaController.Builder(app, token).buildAsync()
    private var controller: MediaController? = null

    init {
        viewModelScope.launch {
            server.collectLatest { current ->
                if (current == null) return@collectLatest
                graph.catalog.schedule(current)
                var previous: Boolean? = null
                combine(graph.network.connected, current.reachable) { connected, reachable -> connected && reachable }
                    .distinctUntilChanged().collect { online ->
                        if (online && previous == false) graph.catalog.schedule(current, force = true)
                        previous = online
                    }
            }
        }
        viewModelScope.launch {
            combine(server, preferences) { connected, prefs ->
                prefs.showPodcasts to (connected != null && prefs.podcastAlertsEnabled)
            }.distinctUntilChanged().collect { (visible, alertsEnabled) ->
                PodcastNotifications.schedule(app, alertsEnabled)
                if (!visible) PodcastNotifications.dismiss(app)
            }
        }
        viewModelScope.launch {
            try {
                controller = controllerFuture.await().also {
                    it.addListener(this@EggPlayerModel)
                    updatePlayback(it, reloadQueue = true)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                alerts.send("Could not connect to playback.")
            }
        }
    }

    fun connect(address: String, user: String, password: String, onSuccess: () -> Unit) {
        if (_connecting.value) return
        _connecting.value = true
        _connectionError.value = null
        viewModelScope.launch {
            try {
                val newServer = Server.parse(address, user, password)
                val previous = server.value
                graph.api(newServer).ping()
                if (previous?.key != newServer.key) resetAccount()
                withContext(Dispatchers.IO) { graph.settings.configure(newServer) }
                graph.offline.loaded.await()
                graph.offline.serverChanged(previous, newServer)
                onSuccess()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                _connectionError.value = error.userMessage()
            } finally {
                _connecting.value = false
            }
        }
    }

    fun disconnect() {
        if (_connecting.value) return
        val previous = server.value
        resetAccount()
        graph.settings.disconnect()
        graph.offline.serverChanged(previous, null)
        _connectionError.value = null
    }

    private fun resetAccount() {
        cancelCatalogScan()
        _playback.value = Playback()
        _stars.value = emptyMap()
        refresh()
    }

    fun clearConnectionError() { _connectionError.value = null }
    fun openPodcast(account: String, show: String) { _podcastDestination.value = account to show }
    fun consumePodcastDestination() { _podcastDestination.value = null }
    fun preferences(value: Preferences) = graph.settings.update(value)
    fun refresh() { _revision.value += 1 }

    internal suspend fun checkConnection(server: Server) {
        try {
            graph.api(server).ping()
        } catch (_: IOException) {
            // Browse screens keep using the saved catalog while the server is unreachable.
        }
    }

    internal fun syncOfflineLibrary(server: Server) = graph.catalog.schedule(server, force = true)

    fun albumPlay(id: String) = action {
        val tracks = album(id).tracks
        if (this.server.key == this@EggPlayerModel.server.value?.key) play(tracks)
    }

    fun playLibraryMix() {
        val current = server.value ?: return
        if (!graph.isOnline(current)) {
            play(downloadedTracks(current).shuffled().take(30))
            return
        }
        playSelection("No tracks in this mix.") {
            val mix = server.browseCache.entry(BrowseKeys.libraryMix)
            mix.update(::libraryMix)
            mix.value.value.orEmpty()
        }
    }

    fun playGenre(genre: String) {
        val current = server.value ?: return
        if (graph.isOnline(current)) playSelection("No tracks in this genre.") { randomSongs(genre) }
        else {
            val tracks = downloadedTracks(current).filter { it.genre.equals(genre, ignoreCase = true) }
            if (tracks.isEmpty()) notify("No downloaded tracks in this genre.") else play(tracks, shuffle = true)
        }
    }

    internal fun downloadedTracks(server: Server) = downloads.value.values.asSequence()
        .filter { it.account == server.key && it.complete }.map { it.track }.toList()

    fun playRadio(seed: Track) = playSelection("No related tracks are available.") {
        val related = radio(seed, emptySet())
        if (related.isEmpty()) emptyList() else listOf(seed) + related
    }

    private fun playSelection(emptyMessage: String, tracks: suspend Subsonic.() -> List<Track>) = action {
        val selection = tracks()
        if (this.server.key != this@EggPlayerModel.server.value?.key) return@action
        if (selection.isEmpty()) notify(emptyMessage) else play(selection)
    }

    fun playFromSearch(query: String) = action {
        val tracks = tracksForVoiceSearch(query.trim())
        controllerFuture.await()
        if (this.server.key != this@EggPlayerModel.server.value?.key) return@action
        if (tracks.isEmpty()) notify("No tracks found for this search.") else play(tracks)
    }

    fun play(tracks: List<Track>, index: Int? = null, shuffle: Boolean = false) {
        val currentServer = server.value ?: return
        val player = ready() ?: return
        if (tracks.isEmpty()) return
        val selected = index?.coerceIn(tracks.indices)
        val online = graph.isOnline(currentServer)
        if (online && tracks.any { !it.hasAudio }) return
        val available = if (online) tracks else tracks.filter { graph.offline.isComplete(currentServer, it) }
        if (available.isEmpty() || (!online && selected != null && !graph.offline.isComplete(currentServer, tracks[selected]))) {
            notify("Only downloaded tracks can play offline.")
            return
        }
        player.shuffleModeEnabled = shuffle
        val items = available.map { graph.item(currentServer, it) }
        if (shuffle) player.setMediaItems(items)
        else {
            val start = when {
                selected == null -> 0
                online -> selected
                else -> (0 until selected).count { graph.offline.isComplete(currentServer, tracks[it]) }
            }
            val position = available[start].takeIf { it.isEpisode }?.let { graph.podcasts.position(currentServer, it) }
            player.setMediaItems(items, start, position?.takeIf { it > 0 } ?: C.TIME_UNSET)
        }
        player.prepare()
        player.play()
    }

    internal fun playEpisode(episode: Track) {
        val current = playback.value
        if (current.current?.id != episode.id) play(listOf(episode))
        else if (!current.playWhenReady) togglePlayback()
    }

    fun enqueue(tracks: List<Track>, next: Boolean = false) {
        val currentServer = server.value ?: return
        val player = ready() ?: return
        if (tracks.isEmpty() || tracks.any { !it.hasAudio }) return
        val available = if (graph.isOnline(currentServer)) tracks else tracks.filter { graph.offline.isComplete(currentServer, it) }
        if (available.isEmpty()) {
            notify("Only downloaded tracks can play offline.")
            return
        }
        val items = available.map { graph.item(currentServer, it) }
        val index = if (next && player.mediaItemCount > 0) player.currentMediaItemIndex + 1 else player.mediaItemCount
        player.addMediaItems(index, items)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        notify(if (next) "Added to play next" else "Added to queue")
    }

    fun togglePlayback() {
        val player = ready() ?: return
        if (player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (player.currentMediaItem?.track()?.let { !trackPlayable(it) } == true) {
                notify("Only downloaded tracks can play offline.")
                return
            }
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            player.play()
        }
    }

    suspend fun refreshEpisodeBookmarks(connected: Server, tracks: List<Track>) {
        val store = graph.podcasts
        val local = tracks.filter { it.isEpisode && it.onNavidrome && !graph.playbackSync.bookmarkPending(connected, it.id) }
            .associateBy(Track::id).mapValues { (_, track) -> track to store.position(connected, track) }
        if (local.isEmpty()) return
        val bookmarks = try {
            graph.api(connected).bookmarks()
        } catch (_: java.io.IOException) {
            return
        }
        if (server.value !== connected) return
        for (bookmark in bookmarks) {
            val (track, before) = local[bookmark.id] ?: continue
            if (store.position(connected, track) == before && !graph.playbackSync.bookmarkPending(connected, track.id) &&
                !(playback.value.current?.id == track.id && playback.value.playWhenReady)) {
                store.savePosition(connected, track, bookmark.position)
            }
        }
    }

    fun previous() { controller?.seekToPrevious() }
    fun next() { controller?.seekToNext() }
    fun seek(position: Long) { controller?.seekTo(position) }
    fun position(): Long = controller?.currentPosition ?: 0
    fun shuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun repeat() { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3 } }
    fun select(index: Int) {
        controller?.let {
            if (index !in 0 until it.mediaItemCount) return
            if (it.getMediaItemAt(index).track()?.let { track -> !trackPlayable(track) } == true) return
            it.seekToDefaultPosition(index)
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            it.play()
        }
    }

    private fun trackPlayable(track: Track): Boolean {
        val currentServer = server.value ?: return false
        return track.hasAudio && (graph.isOnline(currentServer) || graph.offline.isComplete(currentServer, track))
    }
    fun removeQueue(index: Int) {
        controller?.let { if (index in 0 until it.mediaItemCount) it.removeMediaItem(index) }
    }
    fun moveQueue(from: Int, to: Int, expectedQueue: List<Track>): Boolean {
        val player = controller ?: return false
        if (expectedQueue != playback.value.queue || from == to ||
            from !in 0 until player.mediaItemCount || to !in 0 until player.mediaItemCount ||
            !player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return false
        player.moveMediaItem(from, to)
        return true
    }
    fun clearQueue() { controller?.clearMediaItems() }

    fun keepCurrentTrack() {
        val player = ready() ?: return
        val index = player.currentMediaItemIndex
        if (index !in 0 until player.mediaItemCount) return
        player.removeMediaItems(index + 1, player.mediaItemCount)
        player.removeMediaItems(0, index)
    }

    fun saveQueue(name: String) {
        val queue = playback.value.queue
        if (queue.isEmpty() || queue.any { !it.onNavidrome }) return
        action {
            createPlaylist(name, queue.map(Track::id))
            refresh()
            notify("Queue saved to $name")
        }
    }

    fun setSleepTimer(minutes: Int) {
        graph.sleepTimer.value = if (minutes == 0) SleepTimer.EndOfTrack
            else SleepTimer.Deadline(SystemClock.elapsedRealtime() + minutes * 60_000L)
    }

    fun cancelSleepTimer() { graph.sleepTimer.value = SleepTimer.Off }

    fun setSpeed(speed: Float) { preferences(preferences.value.copy(speed = speed)) }

    fun setPitch(semitones: Int) {
        preferences(preferences.value.copy(pitchSemitones = semitones.coerceIn(-12, 12)))
    }

    fun scanCatalog() {
        val active = server.value ?: return
        if (scanJob?.isActive == true) return
        _catalogScan.value = CatalogScan.Running(0)
        scanJob = viewModelScope.launch {
            try {
                val stats = graph.api(active).listeningStats { scanned -> _catalogScan.value = CatalogScan.Running(scanned) }
                if (server.value?.key == active.key) _catalogScan.value = CatalogScan.Ready(stats)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (server.value?.key == active.key) _catalogScan.value = CatalogScan.Failed(error.userMessage())
            }
        }
    }

    fun cancelCatalogScan() {
        scanJob?.cancel()
        _catalogScan.value = CatalogScan.Idle
    }

    fun favorite(key: String, id: String, selected: Boolean) {
        val mapKey = "$key:$id"
        val previous = _stars.value[mapKey]
        _stars.value += mapKey to selected
        action(onError = {
            if (_stars.value[mapKey] == selected) {
                _stars.value = if (previous == null) _stars.value - mapKey else _stars.value + (mapKey to previous)
            }
        }) {
            star(key, id, selected)
            refresh()
        }
    }

    fun saveOffline(tracks: List<Track>) {
        val activeServer = server.value ?: return
        val downloadable = tracks.filter(Track::canDownload)
        if (downloadable.isEmpty()) return
        try {
            graph.offline.add(activeServer, downloadable)
            notify("Download queued")
        } catch (error: RuntimeException) {
            notify(error.userMessage())
        }
    }

    fun removeOffline(track: Track) {
        val activeServer = server.value ?: return
        graph.offline.remove(activeServer, track)
    }

    fun action(onError: () -> Unit = {}, block: suspend Subsonic.() -> Unit) {
        val activeServer = server.value ?: return
        viewModelScope.launch {
            try {
                graph.api(activeServer).block()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (server.value?.key == activeServer.key) {
                    onError()
                    alerts.send(error.userMessage())
                }
            }
        }
    }

    fun notify(text: String) { alerts.trySend(text) }

    override fun onEvents(player: Player, events: Player.Events) {
        updatePlayback(player, reloadQueue = events.contains(Player.EVENT_TIMELINE_CHANGED))
    }

    private fun updatePlayback(player: Player, reloadQueue: Boolean) {
        val queue = if (reloadQueue || _playback.value.queue.isEmpty()) {
            (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).track() }
        } else _playback.value.queue
        val current = queue.getOrNull(player.currentMediaItemIndex)
        _playback.value = Playback(queue, player.currentMediaItemIndex, player.isPlaying,
            player.playWhenReady && player.playerError == null && player.playbackState != Player.STATE_ENDED,
            player.playbackState == Player.STATE_BUFFERING, player.shuffleModeEnabled, player.repeatMode,
            player.duration.takeIf { it > 0 } ?: (current?.duration ?: 0) * 1000L,
            player.currentPosition.coerceAtLeast(0), player.hasNextMediaItem())
    }

    override fun onPlayerError(error: PlaybackException) {
        if (playback.value.current?.youtubeAudioId != null) {
            notify("YouTube audio is unavailable. Try again or check the resolver in Settings.")
        } else notify("Playback failed. Check your connection, then press play to retry.")
    }

    private fun ready() = controller.also { if (it == null) notify("Playback is connecting. Try again in a moment.") }

    override fun onCleared() {
        controller?.removeListener(this)
        MediaController.releaseFuture(controllerFuture)
        super.onCleared()
    }
}
