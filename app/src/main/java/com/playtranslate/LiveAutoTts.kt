package com.playtranslate

import android.content.Context
import android.util.Log
import com.playtranslate.audio.AudioRequest
import com.playtranslate.audio.PronunciationPlayer
import com.playtranslate.language.ChineseScriptVariant
import com.playtranslate.language.SourceLangId
import com.playtranslate.tts.TtsReadMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Queues live translations in completion order; each batch finishes before the next starts. */
internal class LiveAutoTts(
    context: Context,
    scope: CoroutineScope,
) {
    private data class Utterance(val text: String, val lang: SourceLangId)

    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)
    private val queue = Channel<List<Utterance>>(Channel.UNLIMITED)
    private val deduper = AutoTranslateSpeechDeduper()

    init {
        scope.launch {
            for (batch in queue) {
                for (utterance in batch) {
                    try {
                        PronunciationPlayer.play(
                            appContext,
                            AudioRequest.sentence(utterance.text, utterance.lang),
                            awaitCompletion = true,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Live auto-TTS failed", e)
                    }
                }
            }
        }
    }

    fun translationCompleted(
        displayId: Int,
        regionKey: String,
        sourceText: String,
        translatedText: String,
        sourceLang: SourceLangId,
        targetLangCode: String,
        targetChineseVariant: ChineseScriptVariant,
        groupIndex: Int?,
        groups: List<OcrManager.OcrGroup>,
    ) {
        if (!prefs.autoPlayTranslation || sourceText.isBlank() || translatedText.isBlank()) return

        val mode = prefs.ttsReadMode
        val resolvedGroupIndex = groupIndex ?: groups.indexOfFirst {
            it.text.trim() == sourceText.trim()
        }.takeIf { it >= 0 }
        val original = sourceText.trim().takeIf(String::isNotEmpty)?.let { Utterance(it, sourceLang) }
        val targetId = if (targetLangCode == ChineseScriptVariant.BACKEND_CODE) {
            SourceLangId.fromCode(targetChineseVariant.code)
        } else {
            SourceLangId.fromCode(targetLangCode)
        }
        if (mode != TtsReadMode.ORIGINAL && targetId == null) return
        val translation = targetId?.let { Utterance(translatedText.trim(), it) }
            ?.takeIf { it.text.isNotEmpty() }
        val selected = when (mode) {
            TtsReadMode.ORIGINAL -> listOfNotNull(original?.let { "original" to it })
            TtsReadMode.TRANSLATION -> listOfNotNull(translation?.let { "translation" to it })
            TtsReadMode.BOTH -> listOfNotNull(
                original?.let { "original" to it },
                translation?.let { "translation" to it },
            )
        }
        if (selected.isEmpty()) return

        val groupId = resolvedGroupIndex?.let { "group:$it" } ?: regionKey
        val key = "$displayId:$groupId"
        val batch = selected.mapNotNull { (role, utterance) ->
            val filteredText = TtsSpeechTextFilter.filter(
                utterance.text,
                prefs.ignoreDialogNamesForTts,
                prefs.ttsIgnoreMinCharacters,
                prefs.ttsIgnoreMaxCharacters,
                prefs.ttsIgnoredWords,
            )
            if (filteredText.isEmpty()) return@mapNotNull null
            val filteredUtterance = utterance.copy(text = filteredText)
            val signature = "${utterance.lang.name}\u0000${filteredText.replace(WHITESPACE, " ").trim()}"
            if (deduper.shouldSpeak("$key:$role", signature)) filteredUtterance else null
        }
        if (batch.isEmpty()) return
        val sent = queue.trySend(batch)
        if (sent.isFailure) {
            Log.w(TAG, "Could not queue live auto-TTS", sent.exceptionOrNull())
        }
    }

    companion object {
        private const val TAG = "LiveAutoTts"
        private val WHITESPACE = Regex("\\s+")
    }
}

/** Filters each spoken line without relying on OCR position or typography. */
internal object TtsSpeechTextFilter {
    fun filter(
        text: String,
        filterShortUnpunctuatedLines: Boolean,
        minCharacters: Int,
        maxCharacters: Int,
        ignoredWords: String,
    ): String {
        val ignoredTerms = ignoredWords.split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
        val ignoredPattern = ignoredTerms.takeIf { it.isNotEmpty() }?.let { terms ->
            Regex(
                "(?iu)(?<![\\p{L}\\p{N}_])(?:${terms.joinToString("|") { Regex.escape(it) }})(?![\\p{L}\\p{N}_])"
            )
        }

        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .mapNotNull { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@mapNotNull null
                if (filterShortUnpunctuatedLines &&
                    line.length in minCharacters..maxCharacters &&
                    line.none(::isPunctuation)
                ) {
                    return@mapNotNull null
                }
                val spokenLine = ignoredPattern?.replace(line, " ")
                    ?.replace(WHITESPACE, " ")
                    ?.trim()
                    ?: line
                spokenLine.takeIf(String::isNotEmpty)
            }
            .joinToString("\n")
    }

    private fun isPunctuation(char: Char): Boolean = when (Character.getType(char)) {
        Character.CONNECTOR_PUNCTUATION.toInt(),
        Character.DASH_PUNCTUATION.toInt(),
        Character.START_PUNCTUATION.toInt(),
        Character.END_PUNCTUATION.toInt(),
        Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt() -> true
        else -> false
    }

    private val WHITESPACE = Regex("\\s+")
}

/** Suppresses unchanged speech for each live region while allowing changed text through. */
internal class AutoTranslateSpeechDeduper {
    private val lastByRegion = LinkedHashMap<String, String>()

    @Synchronized
    fun shouldSpeak(regionKey: String, signature: String): Boolean {
        if (lastByRegion[regionKey] == signature) return false
        lastByRegion[regionKey] = signature
        if (lastByRegion.size > MAX_REGIONS) {
            val oldest = lastByRegion.keys.first()
            lastByRegion.remove(oldest)
        }
        return true
    }

    private companion object {
        const val MAX_REGIONS = 256
    }
}
