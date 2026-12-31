package com.irvingguerra.litedash.feature.music

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.irvingguerra.litedash.core.ui.Label
import com.irvingguerra.litedash.core.ui.LocalColors
import com.irvingguerra.litedash.core.ui.Typography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

internal data class LyricLine(val atMs: Long, val text: String)
internal data class LyricsResult(val lines: List<LyricLine>, val plain: String, val loading: Boolean = false)
private val lyricCache = ConcurrentHashMap<String, LyricsResult>()

@Composable
internal fun rememberLyrics(song: Song?, enabled: Boolean): LyricsResult? {
    var result by remember { mutableStateOf<LyricsResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(song?.title, song?.artist, enabled) {
        result = null
        if (!enabled || song == null || song.title.isBlank()) { loading = false; return@LaunchedEffect }
        val key = song.title.trim() + "|" + song.artist.trim()
        lyricCache[key]?.let { result = it; loading = false; return@LaunchedEffect }
        loading = true
        result = LyricsResult(emptyList(), "", loading = true)
        val found = withContext(Dispatchers.IO) { fetchLyrics(song.title, song.artist) }
        if (found != null) lyricCache[key] = found
        result = found ?: LyricsResult(emptyList(), "")
        loading = false
    }
    return result
}

private fun fetchLyrics(title: String, artist: String): LyricsResult? = runCatching {
    // Search candidates instead of accepting the first exact-lookup result. Prefer Indonesian
    // lyrics when the song has an Indonesian version, then English; otherwise keep the best
    // matching original-language result rather than showing lyrics from a different song.
    val query = "q=" + URLEncoder.encode(listOf(title, artist).filter { it.isNotBlank() }.joinToString(" "), "UTF-8")
    val connection = (URL("https://lrclib.net/api/search?$query").openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 8000
        requestMethod = "GET"
        setRequestProperty("User-Agent", "LiteDash/lyrics (Android)")
        setRequestProperty("Accept", "application/json")
    }
    try {
        if (connection.responseCode != 200) return null
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        val candidates = org.json.JSONArray(body)
        val ranked = (0 until candidates.length()).mapNotNull { index ->
            val json = candidates.optJSONObject(index) ?: return@mapNotNull null
            val candidateTitle = json.optString("trackName")
            val candidateArtist = json.optString("artistName")
            if (!sameTrack(title, candidateTitle)) return@mapNotNull null
            if (artist.isNotBlank() && candidateArtist.isNotBlank() &&
                !sameTrack(artist, candidateArtist) && !sameTrack(candidateArtist, artist)
            ) return@mapNotNull null
            val synced = json.optString("syncedLyrics")
            val plain = json.optString("plainLyrics")
            if (synced.isBlank() && plain.isBlank()) return@mapNotNull null
            val lines = parseLrc(synced)
            val readablePlain = plain.ifBlank {
                synced.lineSequence().map { line ->
                    line.replace(Regex("""^(?:\\[\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?\\])+"""), "").trim()
                }.filter { it.isNotBlank() }.joinToString("\\n")
            }
            val text = readablePlain.ifBlank { synced }
            val languageRank = when (detectLyricsLanguage(text)) {
                LyricsLanguage.INDONESIAN -> 0
                LyricsLanguage.ENGLISH -> 1
                LyricsLanguage.OTHER -> 2
            }
            Triple(languageRank, index, LyricsResult(lines, readablePlain))
        }
        ranked.minWithOrNull(compareBy<Triple<Int, Int, LyricsResult>> { it.first }.thenBy { it.second })?.third
    } finally { connection.disconnect() }
}.getOrNull()

private fun sameTrack(expected: String, actual: String): Boolean {
    fun normalize(value: String) = value.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    val a = normalize(expected)
    val b = normalize(actual)
    return a == b || (a.isNotBlank() && b.isNotBlank() && (a.contains(b) || b.contains(a)))
}

private enum class LyricsLanguage { INDONESIAN, ENGLISH, OTHER }

/** Lightweight word-based preference; does not translate or rewrite the song's lyrics. */
private fun detectLyricsLanguage(text: String): LyricsLanguage {
    val words = Regex("[\\p{L}']+").findAll(text.lowercase()).map { it.value }.toList()
    if (words.isEmpty()) return LyricsLanguage.OTHER
    val indonesian = setOf("yang", "dan", "aku", "kamu", "kau", "tidak", "tak", "dengan", "untuk", "dalam", "cinta", "hati", "ini", "itu", "ku", "mu", "kita", "dia", "sudah", "belum", "ada", "bisa", "akan", "rindu", "sayang", "jangan", "mengapa", "karena", "pada", "bukan", "tetap", "selalu")
    val english = setOf("the", "and", "you", "your", "i", "me", "my", "we", "our", "is", "are", "was", "be", "to", "of", "in", "on", "for", "with", "love", "heart", "don't", "not", "it", "this", "that", "all", "now", "know", "like", "when", "what", "can", "will")
    val idScore = words.count { it in indonesian }
    val enScore = words.count { it in english }
    return when {
        idScore >= 2 && idScore > enScore -> LyricsLanguage.INDONESIAN
        enScore >= 2 && enScore > idScore -> LyricsLanguage.ENGLISH
        else -> LyricsLanguage.OTHER
    }
}

internal fun parseLrc(lrc: String): List<LyricLine> {
    val timestamp = Regex("""\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]""")
    return lrc.lineSequence().flatMap { raw ->
        val matches = timestamp.findAll(raw).toList()
        if (matches.isEmpty()) return@flatMap emptySequence()
        val text = raw.substring(matches.last().range.last + 1).trim()
        if (text.isBlank()) return@flatMap emptySequence()
        matches.asSequence().map { match ->
            val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            LyricLine(
                (match.groupValues[1].toLong() * 60 + match.groupValues[2].toLong()) * 1000 + fraction,
                text,
            )
        }
    }.sortedBy { it.atMs }.toList()
}

@Composable
internal fun LyricsPanel(result: LyricsResult?, song: Song) {
    val c = LocalColors.current
    val position by rememberPosition(song)
    val current = result?.lines?.indexOfLast { it.atMs <= position } ?: -1
    val text = when {
        result == null || result.loading -> stringResource(R.string.lyrics_loading)
        result.lines.isNotEmpty() -> result.lines.drop((current - 1).coerceAtLeast(0)).take(3).joinToString("\n") { it.text }
        else -> result.plain.lineSequence().take(3).joinToString("\n")
    }
    Label(
        text.ifBlank { stringResource(R.string.lyrics_unavailable) },
        Typography.title,
        c.text,
        maxLines = 3,
        modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp, max = 108.dp).padding(top = 10.dp),
    )
}
