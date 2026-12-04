package dev.eggplayer.navidrome.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.eggplayer.navidrome.data.Server
import dev.eggplayer.navidrome.data.ThemeMode
import dev.eggplayer.navidrome.data.Track

private enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Rounded.Home), Search("Search", Icons.Rounded.Search), Library("Library", Icons.Rounded.LibraryMusic),
    Podcasts("Podcasts", Icons.Rounded.Podcasts),
}

private data class Screen(val tab: Tab, val route: String?) {
    val type = route?.substringBefore('/')
    val isPlayer = type == "player"
    val fullScreen = type in setOf("player", "queue", "connection", "lyrics")
}

private fun String.isPodcastRoute() = when (substringBefore('/')) {
    "podcasts", "podcasts-server", "podcast-rss", "podcast-server" -> true
    else -> false
}

data class TrackMenu(val track: Track, val playlistId: String? = null, val playlistIndex: Int? = null)

@Composable
fun EggPlayerApp(model: EggPlayerModel) {
    val prefs by model.preferences.collectAsStateWithLifecycle()
    val server by model.server.collectAsStateWithLifecycle()
    val connected by model.graph.network.connected.collectAsStateWithLifecycle()
    val savedDownloads by model.downloads.collectAsStateWithLifecycle()
    val catalogRevision by model.graph.catalog.revision.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val systemDark = isSystemInDarkTheme()
    val dark = prefs.theme == ThemeMode.Night || (prefs.theme == ThemeMode.Dynamic && systemDark)
    SideEffect {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    EggPlayerTheme(prefs.theme) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val current = server
            if (current == null) ConnectionScreen(model, null, onSaved = {})
            else key(current.key) {
                val reachable by current.reachable.collectAsStateWithLifecycle()
                val online = connected && reachable
                val downloaded = remember(current.key, savedDownloads) {
                    savedDownloads.values.filter { it.account == current.key && it.complete }.map { it.track.id }.toSet()
                }
                LaunchedEffect(current, connected, reachable) {
                    if (connected && !reachable) {
                        while (!current.reachable.value) {
                            kotlinx.coroutines.delay(5_000)
                            model.checkConnection(current)
                        }
                    }
                }
                CompositionLocalProvider(
                    LocalServer provides current,
                    LocalPlaybackAvailability provides PlaybackAvailability(online, downloaded),
                    LocalCatalogRevision provides catalogRevision,
                ) { LibraryApp(model, current, prefs.showPodcasts) }
            }
        }
    }
}

@Composable
private fun LibraryApp(model: EggPlayerModel, server: Server, showPodcasts: Boolean) {
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    var history by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var showPlayerLyrics by rememberSaveable { mutableStateOf(false) }
    val tabState = rememberSaveableStateHolder()
    var trackMenu by remember { mutableStateOf<TrackMenu?>(null) }
    var playlistDialog by remember { mutableStateOf<Track?>(null) }
    val playback by model.playback.collectAsStateWithLifecycle()
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    var requestedNotifications by rememberSaveable { mutableStateOf(false) }
    val requestPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestedNotifications = true
            notification.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val downloads: (List<Track>) -> Unit = { tracks ->
        model.saveOffline(tracks)
        if (!requestedNotifications) requestPermission()
    }
    val requestPodcastNotifications: () -> Unit = { if (!requestedNotifications) requestPermission() }
    val snackbar = remember { SnackbarHostState() }
    val navigate: (String) -> Unit = { route ->
        if ((showPodcasts || !route.isPodcastRoute()) && history.lastOrNull() != route) history = history + route
    }
    val back: () -> Unit = { history = history.dropLast(1) }
    val screen = Screen(tab, history.lastOrNull())
    val ink = LocalInk.current
    val entrance = remember { Animatable(1f) }
    var previousScreen by remember { mutableStateOf(screen) }
    LaunchedEffect(screen, ink) {
        val previous = previousScreen
        previousScreen = screen
        if (ink || screen == previous || screen.isPlayer || previous.isPlayer ||
            coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            entrance.snapTo(1f)
        } else {
            entrance.snapTo(0f)
            entrance.animateTo(1f, tween(
                durationMillis = if (screen.route == null) 110 else 160,
                easing = LinearOutSlowInEasing,
            ))
        }
    }
    val more: (Track) -> Unit = { trackMenu = TrackMenu(it) }
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(it) } }
    val podcastDestination by model.podcastDestination.collectAsStateWithLifecycle()
    LaunchedEffect(showPodcasts) {
        if (!showPodcasts) {
            if (tab == Tab.Podcasts) tab = Tab.Home
            history = history.filterNot(String::isPodcastRoute)
        }
    }
    LaunchedEffect(podcastDestination, server.key, showPodcasts) {
        val target = podcastDestination ?: return@LaunchedEffect
        if (showPodcasts && target.first == server.key) {
            tab = Tab.Podcasts
            history = listOf("podcast-rss/${target.second}")
        }
        model.consumePodcastDestination()
    }
    BackHandler(history.isNotEmpty(), back)

    AnimatedContent(
        targetState = screen,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        contentKey = { it.isPlayer },
        transitionSpec = {
            val transition = when {
                ink -> EnterTransition.None togetherWith ExitTransition.None
                targetState.isPlayer && !initialState.fullScreen -> {
                    slideInVertically(tween(280, easing = FastOutSlowInEasing)) { it } togetherWith
                        ExitTransition.KeepUntilTransitionsFinished
                }
                initialState.isPlayer && !targetState.fullScreen -> {
                    EnterTransition.None togetherWith slideOutVertically(tween(220, easing = FastOutLinearInEasing)) { it }
                }
                else -> EnterTransition.None togetherWith ExitTransition.None
            }
            transition.apply { targetContentZIndex = if (targetState.isPlayer) 1f else 0f }.using(null)
        },
        label = "Now playing transition",
    ) { displayed ->
        val route = displayed.route
        val tabRoot = route == null
        val homeTint = tabRoot && displayed.tab == Tab.Home && !ink
        val outgoing = if (displayed == screen) Modifier else Modifier
            .semantics { hideFromAccessibility() }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }

        Scaffold(
            modifier = outgoing.imePadding(),
            containerColor = if (homeTint) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background,
            contentWindowInsets = if (displayed.fullScreen) WindowInsets(0, 0, 0, 0)
            else WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (!displayed.fullScreen) {
                    Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                        playback.current?.let { track ->
                            MiniPlayer(track, playback.playWhenReady, { navigate("player") }, model::togglePlayback,
                                model::next.takeIf { playback.hasNext })
                        }
                        if (ink) HorizontalDivider()
                        NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                            for (item in Tab.entries) {
                                if (item == Tab.Podcasts && !showPodcasts) continue
                                NavigationBarItem(
                                    selected = displayed.tab == item,
                                    onClick = {
                                        tab = item
                                        history = emptyList()
                                    },
                                    icon = { Icon(item.icon, null) },
                                    label = { Text(item.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    ),
                                )
                            }
                        }
                    }
                }
            },
        ) { frame ->
            val modifier = Modifier.fillMaxSize().padding(frame)
            val motion = if (ink || displayed.isPlayer) Modifier else Modifier.clipToBounds().graphicsLayer {
                val remaining = 1f - entrance.value
                val fade = if (tabRoot) 0.04f else 0.06f
                alpha = 1f - fade * remaining
                translationY = if (tabRoot) 0f else 3.dp.toPx() * remaining
            }
            Column(modifier.then(motion)) {
                val api = remember(server) { model.graph.api(server) }
                if (route == null) {
                    tabState.SaveableStateProvider(displayed.tab.name) {
                        when (displayed.tab) {
                            Tab.Home -> HomeScreen(model, api, navigate, showPodcasts)
                            Tab.Search -> SearchScreen(model, api, navigate, more)
                            Tab.Library -> LibraryScreen(model, api, navigate)
                            Tab.Podcasts -> PodcastsScreen(model, server, null, navigate, requestPodcastNotifications)
                        }
                    }
                } else key(route) {
                    val id = route.substringAfter('/', "")
                    when (displayed.type) {
                        "album" -> AlbumScreen(model, api, id, back, navigate, more, downloads)
                        "artist" -> ArtistScreen(model, api, id, back, navigate, more)
                        "playlist" -> PlaylistScreen(model, api, id, back, { trackMenu = it }, downloads)
                        "albums" -> AlbumBrowser(model, api, id, back, navigate)
                        "genre" -> AlbumBrowser(model, api, "byGenre", back, navigate, genre = id)
                        "artists" -> ArtistsScreen(api, back, navigate)
                        "favorites" -> FavoritesScreen(model, api, back, navigate)
                        "favorite-tracks" -> FavoriteTracksScreen(model, api, back, more)
                        "downloads" -> DownloadsScreen(model, server, back)
                        "podcasts" -> PodcastsScreen(model, server, back, navigate, requestPodcastNotifications)
                        "podcasts-server" -> ServerPodcastsScreen(api, back, navigate)
                        "podcast-server" -> ServerPodcastScreen(model, api, id, back, more)
                        "podcast-rss" -> RssPodcastScreen(model, server, id, back, more)
                        "library-mix" -> LibraryMixScreen(model, api, back, more)
                        "stats" -> ListeningStatsScreen(model, api, back, navigate, more)
                        "history" -> RecentTracksScreen(model, server, back, more)
                        "track" -> TrackDetailsScreen(model, api, id, back)
                        "settings" -> SettingsScreen(model, server, back, { navigate("connection") }, requestPermission)
                        "connection" -> ConnectionScreen(model, server, back, back)
                        "player" -> PlayerScreen(model, api, playback, back, navigate, more,
                            showLyrics = showPlayerLyrics, onShowLyricsChange = { showPlayerLyrics = it })
                        "queue" -> QueueScreen(model, playback, back)
                        "lyrics" -> LyricsScreen(model, api, playback, back)
                    }
                }
            }
        }
    }
    trackMenu?.let { selection ->
        TrackActions(
            model, selection, close = { trackMenu = null }, navigate = navigate, download = { downloads(listOf(it)) },
            addToPlaylist = { playlistDialog = it },
        )
    }
    playlistDialog?.let { track ->
        AddToPlaylistDialog(model, server, track) { playlistDialog = null }
    }
}

@Composable
private fun MiniPlayer(track: Track, playing: Boolean, onOpen: () -> Unit, onToggle: () -> Unit,
    onNext: (() -> Unit)?) {
    val shape = RoundedCornerShape(17.dp)
    val colors = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
        shape = shape, color = colors.surfaceContainerHigh,
        border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Open player", onClick = onOpen)
                .padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Cover(track.cover, Modifier.size(43.dp), 160, RoundedCornerShape(8.dp))
                TextRows(track.title, track.artist, Modifier.weight(1f))
            }
            IconButton(onClick = onToggle, modifier = Modifier.padding(end = if (onNext == null) 5.dp else 0.dp)) {
                PlayPauseIcon(playing)
            }
            if (onNext != null) IconButton(onNext, Modifier.padding(end = 5.dp)) {
                Icon(Icons.Rounded.SkipNext, "Skip to next track")
            }
        }
    }
}

@Composable
fun FullScreen(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxSize()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .navigationBarsPadding()) { content() }
}
