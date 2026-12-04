package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.data.Album
import dev.eggplayer.navidrome.data.BrowseKeys
import dev.eggplayer.navidrome.data.Subsonic

private enum class HomeFeed(val label: String) {
    All("All"), Recent("Recently played"), New("New additions"),
}

private val HomeShelves = setOf("newest", "recent", "frequent")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(model: EggPlayerModel, api: Subsonic, navigate: (String) -> Unit) {
    var feed by rememberSaveable { mutableStateOf(HomeFeed.All) }
    var refresh by remember(api.server) { mutableIntStateOf(0) }
    var pendingShelves by remember(api.server) { mutableStateOf(emptySet<String>()) }
    var refreshFailed by remember(api.server) { mutableStateOf(false) }
    val request = refresh
    fun shelfLoaded(order: String, succeeded: Boolean) {
        if (request != refresh || order !in pendingShelves) return
        if (!succeeded) refreshFailed = true
        pendingShelves -= order
        if (pendingShelves.isEmpty() && refreshFailed) model.notify("Couldn’t refresh all of Home.")
    }
    val refreshHome: () -> Boolean = {
        if (pendingShelves.isNotEmpty()) false
        else {
            refreshFailed = false
            pendingShelves = HomeShelves
            refresh++
            true
        }
    }
    val (fresh, retryFresh) = loadRemote(api, BrowseKeys.shelf("newest"), request,
        onLoadComplete = { shelfLoaded("newest", it) }, load = { api.albums("newest", 12) })
    val (recent, retryRecent) = loadRemote(api, BrowseKeys.shelf("recent"), request,
        onLoadComplete = { shelfLoaded("recent", it) }, load = { api.albums("recent", 12) })
    val (frequent, _) = loadRemote(api, BrowseKeys.shelf("frequent"), request,
        onLoadComplete = { shelfLoaded("frequent", it) }, load = { api.albums("frequent", 12) })
    val additions = (fresh as? Remote.Ready)?.value.orEmpty()
    val recents = (recent as? Remote.Ready)?.value.orEmpty()
    val mostPlayed = (frequent as? Remote.Ready)?.value.orEmpty()
    val picks = remember(recents) { recents.distinctBy(Album::id).take(6) }
    val mixAlbum = mostPlayed.firstOrNull() ?: recents.firstOrNull() ?: additions.firstOrNull()
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val ink = LocalInk.current
    val backdrop = if (ink) Modifier else Modifier.background(
        Brush.verticalGradient(listOf(colors.primaryContainer, colors.background), endY = with(density) { 365.dp.toPx() }),
    )
    val openAlbum: (Album) -> Unit = { navigate("album/${it.id}") }

    val rows: LazyListScope.() -> Unit = {
        item("home-header") {
            Row(
                Modifier.fillMaxWidth().padding(start = ScreenSide, end = 10.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EggPlayerMark(Modifier.size(29.dp))
                Text(stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton({ navigate("settings") }) { Icon(Icons.Rounded.Settings, "Settings") }
            }
            LazyRow(
                contentPadding = PaddingValues(start = ScreenSide, end = ScreenSide, top = 4.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(HomeFeed.entries) { choice ->
                    FilterChip(
                        selected = choice == feed,
                        onClick = { feed = choice },
                        label = { Text(choice.label) },
                        shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = colors.surfaceContainerHigh,
                            selectedContainerColor = colors.primary,
                            selectedLabelColor = colors.onPrimary,
                        ),
                    )
                }
                item { FilterChip(false, { navigate("podcasts") }, { Text("Podcasts") }, shape = CircleShape) }
            }
        }

        when (feed) {
            HomeFeed.All -> {
                item("quick-picks") {
                    QuickPicks(picks, { navigate("favorites") }, { navigate("downloads") }, openAlbum)
                }
                if (mixAlbum == null) item("home-state") {
                    when (fresh) {
                        Remote.Loading -> Loading()
                        is Remote.Failed -> StateMessage("Couldn’t load Home", fresh.message, retryFresh)
                        is Remote.Ready -> StateMessage("Your library is empty", "Add music to Navidrome and refresh Home.")
                    }
                }
                if (mixAlbum != null) item("library-mix") {
                    HomeActionCard(
                        "Library mix", "Shuffle tracks from your library",
                        mixAlbum.cover,
                        onClick = { navigate("library-mix") }, onPlay = model::playLibraryMix, playLabel = "Play shuffle mix",
                    )
                }
                albumShelf(mostPlayed, "Most played", { navigate("albums/frequent") }, openAlbum)
                albumShelf(additions, "New in your library", { navigate("albums/newest") }, openAlbum)
                item("browse-all") {
                    OutlinedButton(
                        { navigate("albums/alphabeticalByName") },
                        Modifier.padding(horizontal = ScreenSide, vertical = 9.dp),
                    ) { Text("Browse all albums") }
                }
            }

            HomeFeed.Recent -> {
                item("on-device-history") {
                    CatalogRow("Track history", "Recently played on this device", null, Icons.Rounded.History) {
                        navigate("history")
                    }
                }
                albumFeed(recent, retryRecent, "Recently played albums", "No album plays recorded", openAlbum)
            }

            HomeFeed.New -> {
                additions.firstOrNull()?.let { latest ->
                    item("latest") {
                        HomeActionCard(
                            latest.title, latest.artist, latest.cover,
                            { openAlbum(latest) }, { model.albumPlay(latest.id) }, "Play ${latest.title}",
                        )
                    }
                }
                albumFeed(fresh, retryFresh, "Recently added albums", "No albums yet", openAlbum,
                    skipFirst = true)
            }
        }

        item("listening-stats") {
            ListeningStatsCard(mostPlayed.firstOrNull()) { navigate("stats") }
        }
    }
    val refreshing = pendingShelves.isNotEmpty()
    val pullState = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { refreshHome() },
        modifier = Modifier.fillMaxSize().then(backdrop).semantics {
            customActions = listOf(CustomAccessibilityAction("Refresh home", refreshHome))
        },
        state = pullState,
        indicator = {
            if (!ink) {
                PullToRefreshDefaults.Indicator(
                    state = pullState, isRefreshing = refreshing, modifier = Modifier.align(Alignment.TopCenter),
                )
            } else if (refreshing) {
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    shape = CircleShape, color = colors.surface,
                    border = BorderStroke(1.dp, colors.outline),
                ) {
                    Text("Refreshing…", Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        },
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp), content = rows)
    }
}

@Composable
private fun ListeningStatsCard(topAlbum: Album?, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val subtitle = if (topAlbum == null) "Play counts and rankings from Navidrome"
    else {
        val plays = topAlbum.playCount?.let(::playsLabel)
        if (plays == null) "Most played · ${topAlbum.title}" else "${topAlbum.title} · $plays"
    }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = ScreenSide, vertical = 5.dp),
        shape = RoundedCornerShape(13.dp),
        color = colors.surfaceContainer,
        border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null,
    ) {
        Row(
            Modifier.clickable(role = Role.Button, onClickLabel = "Open listening stats", onClick = open)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.BarChart, null, Modifier.size(24.dp), tint = colors.primary)
            TextRows("Listening stats", subtitle, Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun QuickPicks(albums: List<Album>, favorites: () -> Unit, downloads: () -> Unit, open: (Album) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = ScreenSide), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            PickTile("Favorites", Icons.Rounded.Favorite, null, Modifier.weight(1f), favorites)
            PickTile("Downloads", Icons.Rounded.Download, null, Modifier.weight(1f), downloads)
        }
        for (pair in albums.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (album in pair) {
                    PickTile(album.title, Icons.Rounded.Album, album.cover, Modifier.weight(1f)) { open(album) }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun PickTile(title: String, icon: ImageVector, cover: String?, modifier: Modifier, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalInk.current
    Surface(
        modifier, shape = RoundedCornerShape(9.dp), color = colors.surfaceContainerHigh,
        border = if (ink) BorderStroke(1.dp, colors.outline) else null,
    ) {
        Row(Modifier.clickable(role = Role.Button, onClick = open).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (cover != null) Cover(cover, Modifier.size(56.dp), 160, RectangleShape)
            else Box(
                Modifier.size(56.dp).background(if (ink) colors.surface else colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = if (ink) colors.primary else colors.onPrimaryContainer) }
            Text(title, modifier = Modifier.weight(1f).padding(horizontal = 9.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun HomeActionCard(title: String, subtitle: String, cover: String?,
    onClick: () -> Unit, onPlay: () -> Unit, playLabel: String) {
    val colors = MaterialTheme.colorScheme
    val ink = LocalInk.current
    Surface(
        Modifier.fillMaxWidth().padding(start = ScreenSide, end = ScreenSide, top = 17.dp, bottom = 8.dp),
        shape = RoundedCornerShape(17.dp), color = if (ink) colors.surface else colors.primaryContainer,
        contentColor = if (ink) colors.onSurface else colors.onPrimaryContainer,
        border = if (ink) BorderStroke(1.dp, colors.outline) else null,
    ) {
        Row(Modifier.clickable(role = Role.Button, onClick = onClick).padding(11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(cover, Modifier.size(76.dp), 320, RoundedCornerShape(10.dp), Icons.Rounded.Shuffle)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            FilledIconButton(onPlay) { Icon(Icons.Rounded.PlayArrow, playLabel) }
        }
    }
}

private fun LazyListScope.albumShelf(albums: List<Album>, title: String, browse: () -> Unit, open: (Album) -> Unit) {
    if (albums.isEmpty()) return
    item(title) {
        Column(Modifier.padding(top = 10.dp)) {
            SectionHeader(title, action = browse)
            AlbumRail(albums, open)
        }
    }
}

private fun LazyListScope.albumFeed(state: Remote<List<Album>>, retry: () -> Unit, title: String,
    emptyTitle: String, open: (Album) -> Unit, skipFirst: Boolean = false) {
    item("$title-heading") { SectionHeader(title, Modifier.padding(vertical = 10.dp)) }
    when (state) {
        Remote.Loading -> item { Loading() }
        is Remote.Failed -> item { StateMessage("Couldn’t load albums", state.message, retry) }
        is Remote.Ready -> {
            if (state.value.isEmpty()) item { StateMessage(emptyTitle) }
            val albums = if (skipFirst) state.value.drop(1) else state.value
            items(albums.distinctBy(Album::id), key = { "album:${it.id}" }) { album ->
                CatalogRow(album.title, album.artist, album.cover, Icons.Rounded.Album) { open(album) }
            }
        }
    }
}
