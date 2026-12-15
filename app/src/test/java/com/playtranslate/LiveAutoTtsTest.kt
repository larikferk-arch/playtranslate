package com.playtranslate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAutoTtsTest {

    @Test
    fun `filters only lines within the configured range that have no punctuation`() {
        assertEquals(
            "This is a sentence!\nThis line is longer than fifteen characters",
            TtsSpeechTextFilter.filter(
                "Mira\nThis is a sentence!\nThis line is longer than fifteen characters",
                filterShortUnpunctuatedLines = true,
                minCharacters = 1,
                maxCharacters = 15,
                ignoredWords = "",
            ),
        )
    }

    @Test
    fun `respects configured minimum and maximum and treats commas as punctuation`() {
        assertEquals(
            "Hi\nHello,\nThis line is outside the maximum",
            TtsSpeechTextFilter.filter(
                "Hi\nHey\nWelcome\nHello,\nThis line is outside the maximum",
                filterShortUnpunctuatedLines = true,
                minCharacters = 3,
                maxCharacters = 7,
                ignoredWords = "",
            ),
        )
    }

    @Test
    fun `ignores configured words without regard to case or matching inside other words`() {
        assertEquals(
            "Hello there!\nVendor stays",
            TtsSpeechTextFilter.filter(
                "V hello ZEN there!\nVendor stays\nZEN",
                filterShortUnpunctuatedLines = false,
                minCharacters = 1,
                maxCharacters = 15,
                ignoredWords = " V, zen ",
            ),
        )
    }

    @Test
    fun `ignored words apply even when short-line filtering is disabled`() {
        assertEquals(
            "Wait!",
            TtsSpeechTextFilter.filter(
                "Mira\nWait!",
                filterShortUnpunctuatedLines = false,
                minCharacters = 1,
                maxCharacters = 15,
                ignoredWords = "Mira",
            ),
        )
    }

    @Test
    fun `deduplicates unchanged text per region but accepts updates`() {
        val deduper = AutoTranslateSpeechDeduper()

        assertTrue(deduper.shouldSpeak("0:group:1", "original"))
        assertFalse(deduper.shouldSpeak("0:group:1", "original"))
        assertTrue(deduper.shouldSpeak("0:group:1", "updated"))
        assertTrue(deduper.shouldSpeak("0:group:2", "original"))
    }
}
