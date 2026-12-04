package dev.eggplayer.navidrome.data

import java.util.Locale

private val lrcTimestamp = Regex("""^\[(\d{1,5}):([0-5]\d)(?:[.:](\d{1,3}))?]""")
private val lrcOffset = Regex("""^\[offset:([+-]?\d+)]$""", RegexOption.IGNORE_CASE)
private val lrcMetadata = Regex("""^\[(?:ar|al|ti|au|by|offset|re|ve|length):[^]]*]$""", RegexOption.IGNORE_CASE)

internal fun parseLyrics(input: String): Lyrics {
    val rows = input.removePrefix("\uFEFF").trim().lines().map(String::trim)
    val offset = rows.firstNotNullOfOrNull { lrcOffset.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }
        ?.coerceIn(-60_000, 60_000) ?: 0L
    val timed = buildList {
        for (row in rows) {
            var text = row
            val times = mutableListOf<Long>()
            while (true) {
                val match = lrcTimestamp.find(text) ?: break
                val (_, minutes, seconds, fraction) = match.groupValues
                times += (minutes.toLong() * 60_000 + seconds.toLong() * 1000 + fraction.padEnd(3, '0').toLong() - offset)
                    .coerceAtLeast(0L)
                text = text.substring(match.range.last + 1)
            }
            times.forEach { add(LyricLine(text.trim(), it)) }
        }
    }
    if (timed.any { it.text.isNotBlank() }) return Lyrics(timed.distinct().sortedBy(LyricLine::startMs), synced = true)
    val plain = rows.filterNot { lrcMetadata.matches(it) || lrcTimestamp.matches(it) }.joinToString("\n").trim()
    return Lyrics(if (plain.isEmpty()) emptyList() else plain.lines().map { LyricLine(it, null) }, synced = false)
}

internal fun estimateLyrics(lyrics: Lyrics, durationMs: Long): Lyrics {
    if (lyrics.synced || durationMs <= 0) return lyrics
    val lines = lyrics.lines.filter { it.text.isNotBlank() }
    if (lines.isEmpty()) return lyrics
    val intro = (durationMs / 10).coerceAtMost(6_000L)
    val span = durationMs - intro - (durationMs / 15).coerceAtMost(4_500L)
    val weights = lines.map { it.text.length.coerceIn(8, 80) }
    val total = weights.sum().toDouble()
    var used = 0
    val timed = lines.mapIndexed { index, line ->
        val position = intro + (used / total * span).toLong()
        used += weights[index]
        line.copy(startMs = position)
    }
    return Lyrics(timed, synced = true, estimated = true)
}

internal fun Lyrics.asSidecar(): String = lines.joinToString(separator = "\n", postfix = "\n") { line ->
    val start = line.startMs?.takeIf { synced }
    val timestamp = if (start == null) "" else String.format(Locale.ROOT, "[%02d:%02d.%03d]",
        start / 60_000, (start / 1000) % 60, start % 1000)
    timestamp + line.text
}
