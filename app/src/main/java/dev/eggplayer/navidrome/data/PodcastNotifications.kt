package dev.eggplayer.navidrome.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.eggplayer.navidrome.InstalledData
import dev.eggplayer.navidrome.MainActivity
import dev.eggplayer.navidrome.R
import dev.eggplayer.navidrome.appGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.TimeUnit

internal object PodcastNotifications {
    const val OPEN_SHOW = InstalledData.OPEN_PODCAST
    const val ACCOUNT = "podcastAccount"
    const val SHOW = "podcastShow"
    private const val WORK = InstalledData.PODCAST_UPDATES_WORK
    private const val CHANNEL = InstalledData.PODCAST_CHANNEL

    fun schedule(context: Context, enabled: Boolean) {
        val work = WorkManager.getInstance(context)
        if (enabled) {
            val request = PeriodicWorkRequestBuilder<PodcastUpdatesWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
            work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        } else work.cancelUniqueWork(WORK)
    }

    fun dismiss(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (notification in manager.activeNotifications) {
            if (notification.notification.channelId == CHANNEL) manager.cancel(notification.tag, notification.id)
        }
    }

    fun post(context: Context, server: Server, show: PodcastShow, episodes: List<Track>) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "New podcast episodes",
            NotificationManager.IMPORTANCE_DEFAULT))
        val intent = Intent(context, MainActivity::class.java).apply {
            action = OPEN_SHOW
            data = Uri.parse("eggplayer://podcasts/${server.key}/${show.id}")
            putExtra(ACCOUNT, server.key)
            putExtra(SHOW, show.id)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val body = if (episodes.size == 1) episodes.first().title else "${episodes.size} new episodes"
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_podcast_status)
            .setContentTitle(show.title).setContentText(body).setContentIntent(tap).setAutoCancel(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(episodes.take(5).joinToString("\n", transform = Track::title)))
            .build()
        try {
            manager.notify("${server.key}:${show.id}", 0, notification)
        } catch (_: SecurityException) {
            // The system notification permission may have changed after the check above.
        }
    }
}

open class PodcastUpdatesWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.appGraph
        val server = graph.settings.server.value ?: return Result.success()
        if (!graph.settings.preferences.value.podcastAlertsEnabled) return Result.success()
        graph.podcasts.loadShows(server)
        for (batch in graph.podcasts.shows(server).value.orEmpty().chunked(4)) {
            if (graph.settings.server.value !== server || !graph.settings.preferences.value.podcastAlertsEnabled) break
            coroutineScope {
                batch.map { show -> async {
                    try {
                        graph.podcasts.refresh(server, show)
                    } catch (failure: Exception) {
                        if (failure is CancellationException) throw failure
                    }
                } }.awaitAll()
            }
        }
        return Result.success()
    }
}
