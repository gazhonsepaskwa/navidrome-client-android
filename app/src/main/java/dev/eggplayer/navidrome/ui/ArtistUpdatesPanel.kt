package dev.eggplayer.navidrome.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.eggplayer.navidrome.data.Artist
import dev.eggplayer.navidrome.data.ArtistArticle
import dev.eggplayer.navidrome.data.ArtistConcert
import dev.eggplayer.navidrome.data.ArtistIdentity
import dev.eggplayer.navidrome.data.ArtistRelease
import dev.eggplayer.navidrome.data.ArtistReleases
import dev.eggplayer.navidrome.data.BrowseKey
import dev.eggplayer.navidrome.data.Subsonic
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun ArtistUpdatesPanel(model: EggPlayerModel, api: Subsonic, artist: Artist, refresh: Int) {
    val updates = model.graph.artistUpdates
    val (identity, retryIdentity) = loadRemote(api,
        BrowseKey<ArtistIdentity>("artist-identity", listOf(artist.id, artist.name, artist.musicBrainzId)), refresh,
        load = { updates.identify(artist, api) })
    val (news, retryNews) = loadRemote(api, BrowseKey<List<ArtistArticle>>("artist-news", listOf(artist.name)), refresh,
        load = { updates.news(artist.name) })
    val uri = LocalUriHandler.current
    val open: (String) -> Unit = { address ->
        runCatching { uri.openUri(address) }.onFailure { model.notify("Couldn’t open this link.") }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(15.dp)) {
        val id = (identity as? Remote.Ready)?.value?.musicBrainzId
        if (id != null) {
            val (concert, retryConcert) = loadRemote(api, BrowseKey<List<ArtistConcert>>("artist-concert", listOf(id)),
                refresh, load = { updates.nextConcert(id) })
            val (releases, retryReleases) = loadRemote(api, BrowseKey<ArtistReleases>("artist-releases", listOf(id)),
                refresh, load = { updates.releases(id) })
            ConcertCard(concert, retryConcert, open)
            when (releases) {
                Remote.Loading -> UpdateSection("Releases", "Checking MusicBrainz…")
                is Remote.Failed -> UpdateSection("Releases", "Couldn’t load releases.", retryReleases)
                is Remote.Ready -> {
                    ReleaseSection("Latest releases", releases.value.latest, "No releases listed.", open)
                    ReleaseSection("Upcoming releases", releases.value.upcoming, "No upcoming releases listed.", open)
                }
            }
        } else {
            val concert: Remote<List<ArtistConcert>> = when (identity) {
                Remote.Loading -> Remote.Loading
                is Remote.Failed -> Remote.Failed("Couldn’t match this artist on MusicBrainz.")
                is Remote.Ready -> Remote.Ready(emptyList())
            }
            ConcertCard(concert, retryIdentity, open, empty = "No unambiguous MusicBrainz match for this artist.")
        }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("Artist news", style = MaterialTheme.typography.titleLarge)
            when (news) {
                Remote.Loading -> UpdateText("Checking for recent news…")
                is Remote.Failed -> {
                    UpdateText("Couldn’t load artist news.")
                    TextButton(retryNews) { Text("Try again") }
                }
                is Remote.Ready -> {
                    if (news.value.isEmpty()) UpdateText("No recent articles found.")
                    news.value.forEach { article ->
                        UpdateRow(article.title, listOfNotNull(article.source, article.published?.let(::artistDate))
                            .joinToString(" · ")) { open(article.url) }
                    }
                    if (news.value.isNotEmpty()) UpdateText("From Google News")
                }
            }
        }
    }
}

@Composable
private fun ConcertCard(result: Remote<List<ArtistConcert>>, retry: () -> Unit, open: (String) -> Unit,
    empty: String = "No upcoming concert listed on MusicBrainz.") {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surfaceContainer,
        border = if (LocalInk.current) BorderStroke(1.dp, colors.outline) else null) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Event, null, Modifier.size(24.dp), tint = colors.primary)
                Text("Next concert", style = MaterialTheme.typography.titleLarge)
            }
            when (result) {
                Remote.Loading -> UpdateText("Checking MusicBrainz…")
                is Remote.Failed -> {
                    UpdateText(result.message)
                    TextButton(retry) { Text("Try again") }
                }
                is Remote.Ready -> {
                    val event = result.value.firstOrNull()
                    if (event == null) UpdateText(empty)
                    else {
                        Text(event.title, style = MaterialTheme.typography.titleMedium)
                        UpdateText(listOfNotNull(artistDate(event.date), event.venue).joinToString(" · "))
                        TextButton({ open(event.url) }) { Text("Concert details") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseSection(title: String, releases: List<ArtistRelease>, empty: String, open: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (releases.isEmpty()) UpdateText(empty)
        releases.forEach { release ->
            val date = runCatching { artistDate(LocalDate.parse(release.date)) }.getOrDefault(release.date)
            UpdateRow(release.title, listOfNotNull(release.kind, date).joinToString(" · ")) { open(release.url) }
        }
    }
}

@Composable
private fun UpdateSection(title: String, message: String, retry: (() -> Unit)? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        UpdateText(message)
        if (retry != null) TextButton(retry) { Text("Try again") }
    }
}

@Composable
private fun UpdateRow(title: String, detail: String, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = open).padding(vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (detail.isNotBlank()) UpdateText(detail)
    }
}

@Composable
private fun UpdateText(text: String) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun artistDate(date: LocalDate) = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
