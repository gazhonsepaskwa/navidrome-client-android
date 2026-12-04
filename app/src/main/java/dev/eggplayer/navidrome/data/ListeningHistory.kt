package dev.eggplayer.navidrome.data

import android.content.Context
import androidx.core.content.edit
import dev.eggplayer.navidrome.InstalledData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class RecentTrack(val track: Track, val time: Long)

class ListeningHistory(context: Context) {
    private val data = context.getSharedPreferences(InstalledData.LISTENING_HISTORY, Context.MODE_PRIVATE)
    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    fun tracks(server: Server): List<RecentTrack> =
        records("${server.key}:tracks").objects {
            RecentTrack(Track.from(it.getJSONObject("track")), it.getLong("time"))
        }

    fun record(server: Server, track: Track, time: Long) {
        val entries = (listOf(RecentTrack(track, time)) + tracks(server).filterNot { it.track.id == track.id }).take(100)
        val array = JSONArray()
        entries.forEach { array.put(JSONObject().put("track", it.track.toJson()).put("time", it.time)) }
        write("${server.key}:tracks", array)
    }

    fun searches(server: Server): List<String> {
        val array = records("${server.key}:search")
        return (0 until array.length()).map { array.optString(it) }.filter(String::isNotBlank)
    }

    fun recordSearch(server: Server, query: String) {
        val term = query.trim()
        if (term.isEmpty()) return
        val terms = (listOf(term) + searches(server).filterNot { it.equals(term, ignoreCase = true) }).take(10)
        write("${server.key}:search", JSONArray(terms))
    }

    fun removeSearch(server: Server, term: String) {
        write("${server.key}:search", JSONArray(searches(server).filterNot { it == term }))
    }

    fun clearSearches(server: Server) = write("${server.key}:search", JSONArray())

    private fun records(key: String): JSONArray =
        runCatching { JSONArray(data.getString(key, "[]")) }.getOrElse { JSONArray() }

    private fun write(key: String, entries: JSONArray) {
        data.edit { putString(key, entries.toString()) }
        _revision.value += 1
    }
}
