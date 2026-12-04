package dev.eggplayer.navidrome.data

import java.text.Normalizer

internal data class MergedPodcastEpisodes(val episodes: List<Track>, val aliases: Map<String, String>)
internal data class UnfinishedPodcastEpisode(val show: PodcastShow, val episode: Track, val position: Long)

internal fun latestUnfinishedEpisodes(shows: List<PodcastShow>, position: (Track) -> Long): List<UnfinishedPodcastEpisode> =
    shows.mapNotNull { show ->
        val latest = show.episodes.asSequence().filter(Track::hasAudio).maxByOrNull(Track::episodePublishedAt)
            ?: return@mapNotNull null
        val progress = position(latest)
        if (progress < 0L) null else UnfinishedPodcastEpisode(show, latest, progress)
    }.sortedByDescending { it.episode.episodePublishedAt }

private val titleSeparators = Regex("[^\\p{L}\\p{M}\\p{N}]+")

internal fun mergePodcastEpisodes(rss: List<Track>, uploads: List<Track>, previous: PodcastShow?,
    sameAudioFeed: Boolean): MergedPodcastEpisodes {
    val aliases = previous?.audioEpisodeAliases.orEmpty().toMutableMap()
    val priorEpisodes = previous?.episodes.orEmpty()
    val priorIds = previous?.seenEpisodeIds.orEmpty().toHashSet().apply { priorEpisodes.mapTo(this, Track::id) }
    val priorVideoEpisodes = priorEpisodes.filter { it.legacyYouTubeVideoId != null || it.youtubeAudioId != null }
    val priorByVideo = priorVideoEpisodes.associateBy { it.legacyYouTubeVideoId ?: it.youtubeAudioId }
    val legacyByEnclosure = if (sameAudioFeed) priorVideoEpisodes.filter { it.legacyYouTubeVideoId != null }
        .groupBy(Track::episodeUrl) else emptyMap()
    val enclosureCounts = rss.groupingBy(Track::episodeUrl).eachCount()
    val rssTitleCounts = rss.groupingBy { podcastTitle(it.title) }.eachCount()
    val uploadsByTitle = uploads.groupBy { podcastTitle(it.title) }
    val claimedIds = aliases.values.toHashSet()

    val audio = rss.map { episode ->
        val alias = aliases[episode.id]
        if (alias != null) return@map episode.copy(id = alias)
        if (episode.id in priorIds) return@map episode

        val explicit = episode.youtubeReference?.let(priorByVideo::get)
        val byEnclosure = legacyByEnclosure[episode.episodeUrl]?.singleOrNull()
            ?.takeIf { enclosureCounts[episode.episodeUrl] == 1 }
        val title = podcastTitle(episode.title)
        val byTitle = uploadsByTitle[title]?.singleOrNull()?.youtubeAudioId?.let(priorByVideo::get)
            ?.takeIf { title.isNotEmpty() && rssTitleCounts[title] == 1 }
        val previousId = (explicit ?: byEnclosure ?: byTitle)?.id
        if (previousId == null || !claimedIds.add(previousId)) episode else {
            aliases[episode.id] = previousId
            episode.copy(id = previousId)
        }
    }

    val represented = audio.flatMap { episode ->
        val aliasedVideoId = episode.id.takeIf { it.startsWith("yt-") }?.removePrefix("yt-")
            ?.takeIf(::validYouTubeVideoId)
        listOfNotNull(episode.youtubeReference, aliasedVideoId)
    }.toSet()
    val unpairedUploads = uploads.filterNot { upload ->
        val title = podcastTitle(upload.title)
        upload.youtubeAudioId in represented ||
            (title.isNotEmpty() && rssTitleCounts[title] == 1 && uploadsByTitle[title]?.size == 1)
    }
    val episodes = (audio + unpairedUploads).distinctBy(Track::id).sortedByDescending(Track::episodePublishedAt)
    return MergedPodcastEpisodes(episodes, aliases)
}

private fun podcastTitle(title: String) = Normalizer.normalize(title, Normalizer.Form.NFKC)
    .lowercase().replace(titleSeparators, " ").trim()
