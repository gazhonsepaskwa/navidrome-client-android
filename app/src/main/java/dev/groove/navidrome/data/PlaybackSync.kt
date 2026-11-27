package dev.groove.navidrome.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.groove.navidrome.groove
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal data class RemotePlayQueue(
    val tracks: List<Track>, val index: Int, val position: Long, val changedAt: Long, val changedBy: String?,
)
internal data class RemoteBookmark(val id: String, val position: Long, val changedAt: Long, val comment: String?)

private const val ACCOUNT = "account"

internal class PlaybackSync(context: Context) {
    private val prefs = context.getSharedPreferences("groove_playback_sync", Context.MODE_PRIVATE)
    private val work by lazy { WorkManager.getInstance(context) }
    private val client by lazy {
        val device = prefs.getString("device", null) ?: UUID.randomUUID().toString().take(12)
            .also { prefs.edit().putString("device", it).apply() }
        "Groove-$device"
    }

    fun queuePending(server: Server) = prefs.contains(queueKey(server))
    fun bookmarkPending(server: Server, id: String) = prefs.contains(bookmarkKey(server, id))
    fun knowsQueue(server: Server) = prefs.getBoolean("known:${server.key}", false)
    fun recordRemoteQueue(server: Server) { prefs.edit().putBoolean("known:${server.key}", true).apply() }

    @Synchronized
    fun writeQueue(server: Server, ids: List<String>, index: Int, position: Long) {
        put(server, queueKey(server), JSONObject()
            .put("ids", JSONArray(ids)).put("index", index.coerceIn(0, (ids.size - 1).coerceAtLeast(0)))
            .put("position", position.coerceAtLeast(0L)).put("changed", System.currentTimeMillis()).toString())
    }

    @Synchronized
    fun writeBookmark(server: Server, track: Track, position: Long, duration: Long) {
        put(server, bookmarkKey(server, track.id), JSONObject().put("id", track.id)
            .put("position", position).put("duration", duration).put("changed", System.currentTimeMillis()).toString())
    }

    fun resumePending(server: Server) {
        if (queuePending(server) || prefs.all.keys.any { it.startsWith(bookmarkPrefix(server)) }) schedule(server)
    }

    // A running worker drains replacements. A write after it cleared its last item appends a new worker.
    private fun put(server: Server, key: String, value: String) {
        val wasPending = prefs.contains(key)
        prefs.edit().putString(key, value).apply()
        if (!wasPending) schedule(server)
    }

    private fun schedule(server: Server) {
        val request = OneTimeWorkRequestBuilder<PlaybackSyncWorker>()
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
            .setInputData(workDataOf(ACCOUNT to server.key)).build()
        work.enqueueUniqueWork("groove-playback-sync:${server.key}", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    suspend fun upload(server: Server, api: Subsonic) {
        val queueKey = queueKey(server)
        val rawQueue = prefs.getString(queueKey, null)
        if (rawQueue != null) {
            val local = JSONObject(rawQueue)
            val ids = local.getJSONArray("ids").let { array -> List(array.length(), array::getString) }
            val index = local.getInt("index")
            val position = local.getLong("position")
            val remote = api.playQueue()
            if ((remote.changedBy == client || remote.changedAt <= local.getLong("changed")) &&
                (ids != remote.tracks.map(Track::id) || index != remote.index || position != remote.position)) {
                api.savePlayQueue(ids, index, position, client)
            }
            recordRemoteQueue(server)
            finish(queueKey, rawQueue)
        }
        val bookmarks = prefs.all.filterKeys { it.startsWith(bookmarkPrefix(server)) }
        if (bookmarks.isEmpty()) return
        val remote = api.bookmarks().associateBy(RemoteBookmark::id)
        for ((key, raw) in bookmarks) {
            val payload = raw as? String ?: continue
            val local = JSONObject(payload)
            val id = local.getString("id")
            val position = local.getLong("position")
            val current = remote[id]
            if ((current == null || current.changedAt <= local.getLong("changed") + 2_000L) &&
                current?.position != position) {
                try {
                    api.saveBookmark(id, position, local.getLong("duration"), current?.comment)
                } catch (failure: ServerException) {
                    if (failure.code != 70) throw failure
                }
            }
            finish(key, payload)
        }
    }

    fun pending(server: Server) = queuePending(server) ||
        prefs.all.keys.any { it.startsWith(bookmarkPrefix(server)) }

    @Synchronized
    private fun finish(key: String, raw: String) {
        if (prefs.getString(key, null) == raw) prefs.edit().remove(key).apply()
    }

    private fun queueKey(server: Server) = "queue:${server.key}"
    private fun bookmarkPrefix(server: Server) = "bookmark:${server.key}:"
    private fun bookmarkKey(server: Server, id: String) = bookmarkPrefix(server) + id
}

class PlaybackSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val key = inputData.getString(ACCOUNT) ?: return Result.failure()
        val graph = applicationContext.groove
        val server = graph.settings.server.value?.takeIf { it.key == key } ?: return Result.retry()
        return try {
            while (graph.settings.server.value === server && graph.playbackSync.pending(server)) {
                graph.playbackSync.upload(server, graph.api(server))
            }
            if (graph.playbackSync.pending(server)) Result.retry() else {
                graph.refreshSharedQueue.tryEmit(Unit)
                Result.success()
            }
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
