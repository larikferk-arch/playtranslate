package com.playtranslate

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAutoTtsTest {

    @Test
    fun `filters a compact one-line header above aligned dialogue`() {
        val groups = listOf(
            group("Mira", Rect(10, 10, 50, 20)),
            group("We should leave now.", Rect(11, 22, 180, 42)),
        )

        assertEquals(setOf(0), OcrHeaderNameFilter.headerIndices(groups))
    }

    @Test
    fun `keeps a short dialogue line when its font is not smaller`() {
        val groups = listOf(
            group("Go!", Rect(10, 10, 35, 20)),
            group("Wait.", Rect(10, 22, 55, 32)),
        )

        assertTrue(OcrHeaderNameFilter.headerIndices(groups).isEmpty())
    }

    @Test
    fun `keeps sentence-ending and unaligned short text`() {
        val punctuated = listOf(
            group("Mira?", Rect(10, 10, 50, 20)),
            group("What happened?", Rect(10, 22, 180, 42)),
        )
        val unaligned = listOf(
            group("Mira", Rect(10, 10, 50, 20)),
            group("We should leave now.", Rect(40, 22, 180, 42)),
        )

        assertTrue(OcrHeaderNameFilter.headerIndices(punctuated).isEmpty())
        assertTrue(OcrHeaderNameFilter.headerIndices(unaligned).isEmpty())
    }

    @Test
    fun `keeps multiline headers and headers too far above dialogue`() {
        val multiline = listOf(
            group("Mira\nCaptain", Rect(10, 10, 50, 20), lines = listOf("Mira", "Captain")),
            group("We should leave now.", Rect(10, 22, 180, 42)),
        )
        val distant = listOf(
            group("Mira", Rect(10, 10, 50, 20)),
            group("We should leave now.", Rect(10, 40, 180, 60)),
        )

        assertTrue(OcrHeaderNameFilter.headerIndices(multiline).isEmpty())
        assertTrue(OcrHeaderNameFilter.headerIndices(distant).isEmpty())
    }

    @Test
    fun `deduplicates unchanged text per region but accepts updates`() {
        val deduper = AutoTranslateSpeechDeduper()

        assertTrue(deduper.shouldSpeak("0:group:1", "original"))
        assertFalse(deduper.shouldSpeak("0:group:1", "original"))
        assertTrue(deduper.shouldSpeak("0:group:1", "updated"))
        assertTrue(deduper.shouldSpeak("0:group:2", "original"))
    }

    private fun group(
        text: String,
        bounds: Rect,
        lines: List<String> = listOf(text),
    ): OcrManager.OcrGroup =
        OcrManager.OcrGroup(
            text = text,
            bounds = Rect(bounds),
            lines = lines.mapIndexed { index, line ->
                OcrManager.LineBox(line, Rect(bounds), groupIndex = index)
            },
        )
}
