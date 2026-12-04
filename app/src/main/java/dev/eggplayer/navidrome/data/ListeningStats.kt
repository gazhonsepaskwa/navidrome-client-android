package dev.eggplayer.navidrome.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.PriorityQueue

data class ArtistPlays(val id: String?, val name: String, val count: Long)
data class ListeningStats(
    val plays: Long,
    val tracksWithPlays: Int,
    val scanned: Int,
    val topTracks: List<Track>,
    val topArtists: List<ArtistPlays>,
)

suspend fun Subsonic.listeningStats(progress: suspend (Int) -> Unit): ListeningStats = withContext(Dispatchers.Default) {
    val seen = HashSet<String>()
    val artists = HashMap<String, ArtistPlays>()
    val byPlays = compareBy<Track> { it.playCount ?: 0 }.thenByDescending { it.title }.thenBy { it.id }
    val top = PriorityQueue(byPlays)
    var plays = 0L
    var playedTracks = 0
    var offset = 0
    while (true) {
        val page = catalogTracks(offset, 500)
        if (page.isEmpty()) break
        val newTracks = page.filter { seen.add(it.id) }
        if (newTracks.isEmpty()) throw ServerException("The server stopped advancing through the track list.")
        for (track in newTracks) {
            val count = track.playCount ?: continue
            if (count == 0L) continue
            plays += count
            playedTracks++
            val key = track.artistId ?: "name:${track.artist}"
            val previous = artists[key]?.count ?: 0
            artists[key] = ArtistPlays(track.artistId, track.artist, previous + count)
            top.add(track)
            if (top.size > 15) top.remove()
        }
        offset += page.size
        withContext(Dispatchers.Main.immediate) { progress(seen.size) }
    }
    ListeningStats(
        plays, playedTracks, seen.size, top.sortedWith(byPlays.reversed()),
        artists.values.sortedWith(compareByDescending<ArtistPlays> { it.count }.thenBy { it.name }).take(15),
    )
}
