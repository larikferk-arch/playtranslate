package com.playtranslate

import android.content.Context
import android.graphics.Rect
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
        ignoredHeaderIndices: Set<Int>,
    ) {
        if (!prefs.autoPlayTranslation || sourceText.isBlank() || translatedText.isBlank()) return

        val mode = prefs.ttsReadMode
        val resolvedGroupIndex = groupIndex ?: groups.indexOfFirst {
            it.text.trim() == sourceText.trim()
        }.takeIf { it >= 0 }
        if (prefs.ignoreDialogNamesForTts &&
            resolvedGroupIndex != null && resolvedGroupIndex in ignoredHeaderIndices
        ) return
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
        val batch = selected.filter { (role, utterance) ->
            val signature = "${utterance.lang.name}\u0000${utterance.text.replace(WHITESPACE, " ").trim()}"
            deduper.shouldSpeak("$key:$role", signature)
        }.map { it.second }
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

/** Identifies compact, smaller-font one-line OCR blocks that label the dialogue below. */
internal object OcrHeaderNameFilter {
    fun headerIndices(groups: List<OcrManager.OcrGroup>): Set<Int> {
        val candidates = groups.mapIndexedNotNull { index, group ->
            val line = group.lines.singleOrNull() ?: return@mapIndexedNotNull null
            val text = line.text.trim()
            if (text.isEmpty() || text.length > 20 || text.contains('\n') ||
                text.last() in SENTENCE_ENDING_PUNCTUATION
            ) {
                return@mapIndexedNotNull null
            }
            Candidate(index, line.bounds)
        }

        return candidates.filter { header ->
            val headerHeight = header.bounds.height()
            val headerBottom = header.bounds.bottom
            val next = groups.indices
                .asSequence()
                .filter { it != header.index }
                .mapNotNull { index ->
                    val line = groups[index].lines.firstOrNull() ?: return@mapNotNull null
                    if (line.bounds.top <= header.bounds.top) return@mapNotNull null
                    index to line.bounds
                }
                .minByOrNull { (_, bounds) -> bounds.top }
                ?: return@filter false
            val (nextIndex, nextBounds) = next
            val nextHeight = nextBounds.height()
            val gap = nextBounds.top - headerBottom
            val alignmentTolerance = maxOf(6f, minOf(headerHeight, nextHeight) * 0.5f)
            val immediateGap = maxOf(4f, minOf(headerHeight, nextHeight) * 0.75f)

            nextHeight > 0 && headerHeight > 0 &&
                kotlin.math.abs(header.bounds.left - nextBounds.left) <= alignmentTolerance &&
                gap >= 0 && gap <= immediateGap &&
                headerHeight < nextHeight * 0.8f &&
                nextIndex != header.index
        }.mapTo(linkedSetOf()) { it.index }
    }

    private data class Candidate(val index: Int, val bounds: Rect)

    private val SENTENCE_ENDING_PUNCTUATION = setOf('.', '?', '!', '。', '？', '！', '…')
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
