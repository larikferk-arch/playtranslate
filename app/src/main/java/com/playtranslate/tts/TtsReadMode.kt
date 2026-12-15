package com.playtranslate.tts

/** What a results-page read-aloud action (or Auto-TTS) speaks. */
enum class TtsReadMode {
    ORIGINAL,
    TRANSLATION,
    BOTH;

    /** Utterances in reading order, omitting text that is not available yet. */
    fun <T> ordered(original: T?, translation: T?): List<T> = when (this) {
        ORIGINAL -> listOfNotNull(original)
        TRANSLATION -> listOfNotNull(translation)
        BOTH -> listOfNotNull(original, translation)
    }
}
