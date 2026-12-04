package dev.eggplayer.navidrome

/** Identifiers already used by installed builds or stored on Navidrome. */
internal object InstalledData {
    const val SETTINGS = "groove_settings"
    const val SERVER_CREDENTIALS = "groove_server"
    const val SERVER_KEY_ALIAS = "groove.server"
    const val LISTENING_HISTORY = "groove_history"
    const val QUEUES = "groove_queues"
    const val PODCASTS = "groove_podcasts"
    const val PODCAST_POSITIONS = "groove_episode_positions"
    const val PLAYBACK_SYNC = "groove_playback_sync"

    const val SCROBBLE_WORK_TAG = "groove-scrobbles"
    const val PLAYBACK_SYNC_WORK = "groove-playback-sync"
    const val PODCAST_UPDATES_WORK = "groove-podcast-updates"
    const val PODCAST_CHANNEL = "groove.podcasts"
    const val DOWNLOAD_CHANNEL = "groove.downloads"
    const val OPEN_PODCAST = "dev.groove.navidrome.OPEN_PODCAST"

    // Download requests and cache entries persist URLs containing this host.
    const val MEDIA_HOST = "media.groove.invalid"
    const val OLD_QUEUE_CLIENT_PREFIX = "Groove-"
    const val OLD_PLAYED_BOOKMARK = "Played in Groove"
}
