package dev.eggplayer.navidrome.media

sealed interface SleepTimer {
    data object Off : SleepTimer
    data object EndOfTrack : SleepTimer
    data class Deadline(val elapsedMs: Long) : SleepTimer
}
