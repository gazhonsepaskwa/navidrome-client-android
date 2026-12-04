package dev.eggplayer.navidrome.data

import android.content.Context
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.eggplayer.navidrome.InstalledData
import dev.eggplayer.navidrome.appGraph
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal data class RemotePlayQueue(
    val tracks: List<Track>, val index: Int, val position: Long, val changedAt: Long, val changedBy: String?,
)
internal data class RemoteBookmark(val id: String, val position: Long, val changedAt: Long, val comment: String?)

private data class QueueUpdate(val ids: List<String>, val index: Int, val position: Long, val changedAt: Long)
private data class BookmarkUpdate(val id: String, val position: Long, val duration: Long, val changedAt: Long)
private data class PendingUpdate<T>(val key: String, val raw: String, val value: T)

internal enum class PlaybackSyncKind { QUEUE, BOOKMARKS }

private const val ACCOUNT = "account"
private const val KIND = "kind"

internal class PlaybackSync(context: Context) {
    private val prefs = context.getSharedPreferences(InstalledData.PLAYBACK_SYNC, Context.MODE_PRIVATE)
    private val work by lazy { WorkManager.getInstance(context) }
    private val device by lazy {
        prefs.getString("device", null) ?: UUID.randomUUID().toString().take(12)
            .also { prefs.edit { putString("device", it) } }
    }

    fun queuePending(server: Server) = prefs.contains(queueKey(server))
    fun bookmarkPending(server: Server, id: String) = prefs.contains(bookmarkKey(server, id))
    fun knowsQueue(server: Server) = prefs.getBoolean("known:${server.key}", false)
    fun recordRemoteQueue(server: Server) { prefs.edit { putBoolean("known:${server.key}", true) } }

    @Synchronized
    fun writeQueue(server: Server, ids: List<String>, index: Int, position: Long) {
        put(server, PlaybackSyncKind.QUEUE, queueKey(server), JSONObject()
            .put("ids", JSONArray(ids)).put("index", index.coerceIn(0, (ids.size - 1).coerceAtLeast(0)))
            .put("position", position.coerceAtLeast(0L)).put("changed", System.currentTimeMillis()).toString())
    }

    @Synchronized
    fun writeBookmark(server: Server, track: Track, position: Long, duration: Long) {
        put(server, PlaybackSyncKind.BOOKMARKS, bookmarkKey(server, track.id), JSONObject().put("id", track.id)
            .put("position", position).put("duration", duration).put("changed", System.currentTimeMillis()).toString())
    }

    fun resumePending(server: Server) {
        for (kind in PlaybackSyncKind.entries) {
            if (pending(server, kind)) schedule(server, kind)
        }
    }

    // A running worker drains replacements. A write after it cleared its last item appends a new worker.
    private fun put(server: Server, kind: PlaybackSyncKind, key: String, value: String) {
        val wasPending = prefs.contains(key)
        prefs.edit { putString(key, value) }
        if (!wasPending) schedule(server, kind)
    }

    private fun schedule(server: Server, kind: PlaybackSyncKind) {
        val request = OneTimeWorkRequestBuilder<PlaybackSyncWorker>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
            .setInputData(workDataOf(ACCOUNT to server.key, KIND to kind.name)).build()
        val name = "${InstalledData.PLAYBACK_SYNC_WORK}:${server.key}:${kind.name}"
        work.enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    suspend fun uploadQueue(server: Server, api: Subsonic) {
        val queueKey = queueKey(server)
        val pending = decodeUpdate(queueKey, prefs.all[queueKey]) { json ->
            val ids = json.getJSONArray("ids").let { array -> List(array.length(), array::getString) }
            QueueUpdate(ids, json.getInt("index"), json.getLong("position"), json.getLong("changed"))
        } ?: return
        val local = pending.value
        val remote = api.playQueue()
        val client = "$CLIENT_NAME-$device"
        val changedHere = remote.changedBy == client || remote.changedBy == "${InstalledData.OLD_QUEUE_CLIENT_PREFIX}$device"
        if ((changedHere || remote.changedAt <= local.changedAt) &&
            (local.ids != remote.tracks.map(Track::id) || local.index != remote.index || local.position != remote.position)) {
            api.savePlayQueue(local.ids, local.index, local.position, client)
        }
        recordRemoteQueue(server)
        finish(pending.key, pending.raw)
    }

    suspend fun uploadBookmarks(server: Server, api: Subsonic) {
        val bookmarks = prefs.all.filterKeys { it.startsWith(bookmarkPrefix(server)) }.mapNotNull { (key, raw) ->
            decodeUpdate(key, raw) { json ->
                BookmarkUpdate(json.getString("id"), json.getLong("position"), json.getLong("duration"), json.getLong("changed"))
            }
        }
        if (bookmarks.isEmpty()) return
        val remote = api.bookmarks().associateBy(RemoteBookmark::id)
        for (bookmark in bookmarks) {
            val local = bookmark.value
            val current = remote[local.id]
            if ((current == null || current.changedAt <= local.changedAt + 2_000L) &&
                current?.position != local.position) {
                try {
                    api.saveBookmark(local.id, local.position, local.duration, current?.comment)
                } catch (failure: ServerException) {
                    if (failure.code != 70) throw failure
                }
            }
            finish(bookmark.key, bookmark.raw)
        }
    }

    private fun <T> decodeUpdate(key: String, raw: Any?, decode: (JSONObject) -> T): PendingUpdate<T>? {
        if (raw == null) return null
        if (raw is String) {
            try {
                return PendingUpdate(key, raw, decode(JSONObject(raw)))
            } catch (_: JSONException) {
                // A damaged record must not prevent other pending changes from uploading.
            }
        }
        finish(key, raw)
        return null
    }

    fun pending(server: Server, kind: PlaybackSyncKind) = when (kind) {
        PlaybackSyncKind.QUEUE -> queuePending(server)
        PlaybackSyncKind.BOOKMARKS -> prefs.all.keys.any { it.startsWith(bookmarkPrefix(server)) }
    }

    @Synchronized
    private fun finish(key: String, raw: Any) {
        if (prefs.all[key] == raw) prefs.edit { remove(key) }
    }

    private fun queueKey(server: Server) = "queue:${server.key}"
    private fun bookmarkPrefix(server: Server) = "bookmark:${server.key}:"
    private fun bookmarkKey(server: Server, id: String) = bookmarkPrefix(server) + id
}

open class PlaybackSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val key = inputData.getString(ACCOUNT) ?: return Result.failure()
        val graph = applicationContext.appGraph
        val server = graph.settings.server.value?.takeIf { it.key == key } ?: return Result.success()
        val name = inputData.getString(KIND)
        if (name == null) {
            // Work scheduled before the split has only an account. Hand off its pending records.
            graph.playbackSync.resumePending(server)
            return Result.success()
        }
        val kind = PlaybackSyncKind.entries.find { it.name == name } ?: return Result.failure()
        return try {
            val api = graph.api(server)
            while (graph.settings.server.value === server && graph.playbackSync.pending(server, kind)) {
                when (kind) {
                    PlaybackSyncKind.QUEUE -> graph.playbackSync.uploadQueue(server, api)
                    PlaybackSyncKind.BOOKMARKS -> graph.playbackSync.uploadBookmarks(server, api)
                }
            }
            if (graph.settings.server.value?.key != key) Result.success()
            else if (graph.playbackSync.pending(server, kind)) Result.retry() else {
                graph.refreshSharedQueue.tryEmit(Unit)
                Result.success()
            }
        } catch (_: IOException) {
            if (graph.settings.server.value?.key == key) Result.retry() else Result.success()
        }
    }
}
