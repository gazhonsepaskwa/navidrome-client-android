package dev.eggplayer.navidrome.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.eggplayer.navidrome.InstalledData
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException

private const val SERVER = "server"
private const val TRACK = "track"
private const val STARTED_AT = "startedAt"

class ScrobbleQueue(context: Context) {
    private val work = WorkManager.getInstance(context)

    fun submit(server: Server, track: Track, startedAt: Long) {
        val request = OneTimeWorkRequestBuilder<ScrobbleWorker>()
            .setInputData(workDataOf(SERVER to server.key, TRACK to track.id, STARTED_AT to startedAt))
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED))
            .addTag(tag(server.key))
            .build()
        work.enqueue(request)
    }

    fun pending(server: Server) = work.getWorkInfosByTagFlow(tag(server.key))
        .map { jobs -> jobs.count { !it.state.isFinished } }
        .distinctUntilChanged()

    private fun tag(serverKey: String) = "${InstalledData.SCROBBLE_WORK_TAG}:$serverKey"
}

open class ScrobbleWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val serverKey = inputData.getString(SERVER) ?: return Result.failure()
        val trackId = inputData.getString(TRACK) ?: return Result.failure()
        val startedAt = inputData.getLong(STARTED_AT, 0L)
        if (startedAt <= 0L) return Result.failure()

        val graph = applicationContext.appGraph
        val server = graph.settings.server.value
        if (server?.key != serverKey || !graph.settings.preferences.value.scrobble) return Result.retry()

        return try {
            graph.api(server).scrobble(trackId, startedAt, submission = true)
            Result.success()
        } catch (_: IOException) {
            Result.retry()
        }
    }
}
