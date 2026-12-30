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
    val query = "track_name=" + URLEncoder.encode(title, "UTF-8") +
        "&artist_name=" + URLEncoder.encode(artist, "UTF-8")
    val connection = (URL("https://lrclib.net/api/get?$query").openConnection() as HttpURLConnection).apply {
        connectTimeout = 4500
        readTimeout = 4500
        requestMethod = "GET"
        setRequestProperty("User-Agent", "LiteDash/lyrics")
    }
    try {
        if (connection.responseCode != 200) return null
        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val synced = json.optString("syncedLyrics")
        val plain = json.optString("plainLyrics")
        val lines = parseLrc(synced)
        if (lines.isEmpty() && plain.isBlank()) null else LyricsResult(lines, plain)
    } finally { connection.disconnect() }
}.getOrNull()

private fun parseLrc(lrc: String): List<LyricLine> {
    val regex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?\](.*)""")
    return lrc.lineSequence().mapNotNull { raw ->
        val m = regex.matchEntire(raw.trim()) ?: return@mapNotNull null
        val fraction = m.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        LyricLine((m.groupValues[1].toLong() * 60 + m.groupValues[2].toLong()) * 1000 + fraction, m.groupValues[4].trim())
    }.filter { it.text.isNotBlank() }.toList()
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
    Label(text.ifBlank { stringResource(R.string.lyrics_unavailable) }, Typography.small, c.textMuted, maxLines = 3,
        modifier = Modifier.fillMaxWidth().heightIn(max = 58.dp).padding(top = 6.dp))
}
