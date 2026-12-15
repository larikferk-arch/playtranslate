package com.playtranslate.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class TtsReadModeTest {

    @Test
    fun `both speaks original before translation and omits unavailable text`() {
        assertEquals(listOf("source", "translated"), TtsReadMode.BOTH.ordered("source", "translated"))
        assertEquals(listOf("source"), TtsReadMode.BOTH.ordered("source", null))
        assertEquals(listOf("translated"), TtsReadMode.BOTH.ordered(null, "translated"))
    }

    @Test
    fun `single-text modes only select their requested text`() {
        assertEquals(listOf("source"), TtsReadMode.ORIGINAL.ordered("source", "translated"))
        assertEquals(listOf("translated"), TtsReadMode.TRANSLATION.ordered("source", "translated"))
    }
}
