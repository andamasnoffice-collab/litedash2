package com.irvingguerra.litedash.feature.music

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsTest {
    @Test
    fun parsesMultipleTimestampsOnOneLrcLine() {
        val lines = parseLrc("[00:01.20][00:03.45]First line\n[00:05.00]Second line")

        assertEquals(
            listOf(
                LyricLine(1_200, "First line"),
                LyricLine(3_450, "First line"),
                LyricLine(5_000, "Second line"),
            ),
            lines,
        )
    }

    @Test
    fun acceptsLrcTimestampsWithoutFraction() {
        assertEquals(
            listOf(LyricLine(61_000, "A line")),
            parseLrc("[01:01]A line"),
        )
    }

    @Test
    fun ignoresTimestampOnlyAndUntimedLines() {
        assertEquals(
            listOf(LyricLine(2_000, "Timed")),
            parseLrc("[00:02]\nnot timed\n[00:02]Timed"),
        )
    }
}
