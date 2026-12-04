package dev.groove.navidrome.data

import android.content.Context
import androidx.work.WorkerParameters

// WorkManager persists worker class names across app updates.
class ScrobbleWorker(context: Context, parameters: WorkerParameters) :
    dev.eggplayer.navidrome.data.ScrobbleWorker(context, parameters)

class PlaybackSyncWorker(context: Context, parameters: WorkerParameters) :
    dev.eggplayer.navidrome.data.PlaybackSyncWorker(context, parameters)

class PodcastUpdatesWorker(context: Context, parameters: WorkerParameters) :
    dev.eggplayer.navidrome.data.PodcastUpdatesWorker(context, parameters)
