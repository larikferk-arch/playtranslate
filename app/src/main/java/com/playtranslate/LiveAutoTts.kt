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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Queues live translations for read-aloud. One capture submits its complete
 * translated list ([translationsCompleted]); the list is sorted top-to-bottom
 * before speaking and, when enabled, a pause separates each bubble. A short
 * read history suppresses messages that were already spoken (only new bubbles
 * are read).
 */
internal class LiveAutoTts(
    context: Context,
    scope: CoroutineScope,
) {
    /** One translated OCR block of a capture. [top]/[left] drive reading order. */
    data class Item(
        val displayId: Int,
        val regionKey: String,
        val sourceText: String,
        val translatedText: String,
        val sourceLang: SourceLangId,
        val targetLangCode: String,
        val targetChineseVariant: ChineseScriptVariant,
        val groupIndex: Int?,
        val groups: List<OcrManager.OcrGroup>,
        val top: Int = 0,
        val left: Int = 0,
    )

    private data class Utterance(val text: String, val lang: SourceLangId)

    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)
    private val queue = Channel<List<Utterance>>(Channel.UNLIMITED)
    private val deduper = AutoTranslateSpeechDeduper()
    private val readHistory = LinkedHashSet<String>()

    init {
        scope.launch {
            for (batch in queue) {
                batch.forEachIndexed { index, utterance ->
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
                    if (index < batch.lastIndex && prefs.ttsPauseBetweenBubbles) {
                        delay(prefs.ttsPauseMs.toLong())
                    }
                }
            }
        }
    }

    /** Submit every valid translated block of one capture at once. */
    @Synchronized
    fun translationsCompleted(items: List<Item>) {
        if (!prefs.autoPlayTranslation || items.isEmpty()) return

        val mode = prefs.ttsReadMode
        val onlyNew = prefs.ttsOnlyNewMessages
        val sorted = items.sortedWith(compareBy({ it.top }, { it.left }))
        val batch = ArrayList<Utterance>()
        for (item in sorted) {
            val sourceText = item.sourceText
            val translatedText = item.translatedText
            if (sourceText.isBlank() || translatedText.isBlank()) continue

            val resolvedGroupIndex = item.groupIndex ?: item.groups.indexOfFirst {
                it.text.trim() == sourceText.trim()
            }.takeIf { it >= 0 }
            val original = sourceText.trim().takeIf(String::isNotEmpty)?.let { Utterance(it, item.sourceLang) }
            val targetId = if (item.targetLangCode == ChineseScriptVariant.BACKEND_CODE) {
                SourceLangId.fromCode(item.targetChineseVariant.code)
            } else {
                SourceLangId.fromCode(item.targetLangCode)
            }
            if (mode != TtsReadMode.ORIGINAL && targetId == null) continue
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
            if (selected.isEmpty()) continue

            val groupId = resolvedGroupIndex?.let { "group:$it" } ?: item.regionKey
            val key = "${item.displayId}:$groupId"
            for ((role, utterance) in selected) {
                val filteredText = prefs.filtrarTextoAntesDeFalar(utterance.text)
                if (filteredText.isBlank()) continue
                val normalized = filteredText.replace(WHITESPACE, " ").trim()
                val signature = "${role}:${utterance.lang.name}:$normalized"
                if (onlyNew) {
                    if (!rememberIfNew(role, key, signature)) continue
                } else if (!deduper.shouldSpeak("$key:$role", "${utterance.lang.name}\u0000$normalized")) {
                    continue
                }
                batch.add(utterance.copy(text = filteredText))
            }
        }
        if (batch.isEmpty()) return
        val sent = queue.trySend(batch)
        if (sent.isFailure) {
            Log.w(TAG, "Could not queue live auto-TTS", sent.exceptionOrNull())
        }
    }

    /** Single-block compatibility wrapper. */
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
        top: Int = 0,
        left: Int = 0,
    ) = translationsCompleted(
        listOf(
            Item(
                displayId, regionKey, sourceText, translatedText, sourceLang, targetLangCode,
                targetChineseVariant, groupIndex, groups, top, left,
            )
        )
    )

    /** True when this spoken line is new; records it in the bounded history. */
    private fun rememberIfNew(role: String, regionKey: String, signature: String): Boolean {
        // The region key keeps the per-region dedupe semantics: same text in a
        // new bubble at a new position can still be spoken once.
        val historyKey = "$role\u0000$signature"
        val firstForRegion = deduper.shouldSpeak("$regionKey:$role", signature)
        if (!firstForRegion) return false
        if (readHistory.contains(historyKey)) return false
        readHistory.add(historyKey)
        if (readHistory.size > MAX_HISTORY) {
            val oldest = readHistory.first()
            readHistory.remove(oldest)
        }
        return true
    }

    companion object {
        private const val TAG = "LiveAutoTts"
        private const val MAX_HISTORY = 300
        private val WHITESPACE = Regex("\\s+")
    }
}

/** Filters speech using the currently saved TTS preferences. */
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

        val withoutIgnoredTerms = ignoredPattern?.replace(text, " ") ?: text
        return withoutIgnoredTerms.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .mapNotNull { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty()) return@mapNotNull null
                if (filterShortUnpunctuatedLines &&
                    line.length in minCharacters..maxCharacters &&
                    !line.endsWithAnySentencePunctuation()
                ) {
                    return@mapNotNull null
                }
                val spokenLine = line.replace(WHITESPACE, " ").trim()
                spokenLine.takeIf(String::isNotEmpty)
            }
            .joinToString("\n")
    }

    private fun String.endsWithAnySentencePunctuation(): Boolean =
        endsWith('.') || endsWith('?') || endsWith('!') || endsWith('…')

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
