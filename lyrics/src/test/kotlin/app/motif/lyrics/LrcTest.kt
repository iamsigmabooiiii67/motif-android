package app.motif.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTest {
    @Test fun globalOffsetAppliesToEveryOccurrenceIncludingWords() {
        val lines = Lrc.parse(
            "\uFEFF[ar:Artist]\r\n[00:02]Pause\r\n" +
                "[00:00.1] [00:04.1] <00:00.10>One <00:00.875>two<00:01.0>\r\n[offset:-200]",
        )
        assertEquals(listOf(-100L, 1_800L, 3_900L), lines.map { it.timeMs })
        assertEquals("One two", lines.first().text)
        assertEquals(listOf(Word(-100, "One "), Word(675, "two")), lines.first().words)
        assertEquals(listOf(Word(3_900, "One "), Word(4_675, "two")), lines.last().words)
        assertEquals(lines, Lrc.parse(Lrc.format(lines)))
    }

    @Test fun acceptsCommonPrecisionsAndIgnoresMalformedAndUntimedRows() {
        val lines = Lrc.parse(
            """
            [ti:Header]
            [Offset: +50]
            ordinary text
            [01:60.99]bad seconds
            [00:xy]bad time
            [1:02:30]third
            [00:02.008]first
            [00:04.2]second
            [102:05]
            """.trimIndent(),
        )
        assertEquals(
            listOf(Line(2_058, "first"), Line(4_250, "second"), Line(62_350, "third"), Line(6_125_050, "")),
            lines,
        )
        assertTrue(Lrc.parse("only plain lyrics").isEmpty())
    }

    @Test fun wordTimingRetainsPunctuationUntimedPrefixAndAdjacentSyllables() {
        val lines = Lrc.parse("[00:00]Sing <00:00.600>to<00:00.890>day!\n<00:01.1>日<00:01.3>光")
        assertEquals(listOf(Word(0, "Sing "), Word(600, "to"), Word(890, "day!")), lines[0].words)
        assertEquals(Line(1_100, "日光", listOf(Word(1_100, "日"), Word(1_300, "光"))), lines[1])
        assertEquals(lines, Lrc.parse(Lrc.format(lines)))
    }

    @Test fun seeksUseTheLastCueAtOrBeforeThePlayheadIncludingBlankCues() {
        val lines = Lrc.parse("[00:01]start\n[00:03]other\n[00:03]translation\n[00:05]")
        assertEquals(-1, Lrc.indexAt(emptyList(), Long.MAX_VALUE))
        assertEquals(-1, Lrc.indexAt(lines, 999))
        assertEquals(0, Lrc.indexAt(lines, 1_000))
        assertEquals(2, Lrc.indexAt(lines, 3_000))
        assertEquals(2, Lrc.indexAt(lines, 4_999))
        assertEquals(3, Lrc.indexAt(lines, Long.MAX_VALUE))
        assertEquals(0, Lrc.indexAt(lines, 2_999))
    }
}
