package dev.eggplayer.navidrome.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

internal class LyricsStore(context: Context) {
    private val directory = File(context.filesDir, "lyrics")
    private val lock = Mutex()

    suspend fun load(server: Server, trackId: String): Lyrics? = access(server, trackId, ::read)

    suspend fun cache(server: Server, trackId: String, lyrics: Lyrics): Lyrics = access(server, trackId) { file ->
        read(file) ?: lyrics.also { if (it.lines.isNotEmpty()) write(file, it) }
    }

    suspend fun save(server: Server, trackId: String, lyrics: Lyrics) = access(server, trackId) { file ->
        write(file, lyrics)
    }

    private suspend fun <T> access(server: Server, trackId: String, action: (AtomicFile) -> T): T =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val key = digest("SHA-256", "${server.key}\n$trackId")
                action(AtomicFile(File(directory, "$key.json")))
            }
        }

    private fun read(file: AtomicFile): Lyrics? = try {
        val data = JSONObject(file.readFully().decodeToString())
        val lines = data.optJSONArray("lines").objects { LyricLine(it.getString("text"),
            it.optLong("start", -1).takeIf { start -> start >= 0 }) }
        if (lines.none { it.text.isNotBlank() }) null
        else Lyrics(lines, data.optBoolean("synced"), data.optBoolean("estimated"))
    } catch (_: FileNotFoundException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun write(file: AtomicFile, lyrics: Lyrics) {
        val data = JSONObject().apply {
            put("synced", lyrics.synced)
            put("estimated", lyrics.estimated)
            put("lines", JSONArray().apply {
                lyrics.lines.forEach { line -> put(JSONObject().put("text", line.text).put("start", line.startMs)) }
            })
        }
        val output = file.startWrite()
        try {
            output.write(data.toString().encodeToByteArray())
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }
}
