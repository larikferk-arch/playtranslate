package com.playtranslate

import android.graphics.Color
import android.graphics.Rect
import com.playtranslate.model.TextSegments

/**
 * Filters OCR groups before translation and before any overlay box is drawn.
 *
 * Rules:
 *  - A group of at most [Prefs.translationFilterMaxChars] characters with no
 *    punctuation (`. , ? ! …`) is ignored (names above game bubbles, HUD labels).
 *  - A group made only of blocked words (separated by commas or newlines) is
 *    ignored regardless of length.
 *  - The whole word/name filter can be switched off with
 *    [Prefs.translationFilterEnabled].
 *  - Groups whose vertical center falls in the configured top/bottom screen
 *    safe zones are always dropped.
 */
object TranslationTextFilter {

    const val MAX_CHARS_MIN = 1
    const val MAX_CHARS_MAX = 30
    const val MAX_CHARS_DEFAULT = 15
    const val SAFE_ZONE_MAX_PERCENT = 20

    /** Snapshot of the filter settings, read from [Prefs] once per OCR read. */
    data class Params(
        val enabled: Boolean,
        val maxCharsNoPunctuation: Int,
        val ignoredWords: String,
        val safeTopPercent: Int,
        val safeBottomPercent: Int,
    ) {
        val hasAnyRule: Boolean
            get() = enabled || safeTopPercent > 0 || safeBottomPercent > 0
    }

    fun paramsFrom(prefs: Prefs): Params = Params(
        enabled = prefs.translationFilterEnabled,
        maxCharsNoPunctuation = prefs.translationFilterMaxChars,
        ignoredWords = prefs.translationIgnoredWords,
        safeTopPercent = prefs.safeZoneTopPercent,
        safeBottomPercent = prefs.safeZoneBottomPercent,
    )

    fun parseIgnoredWords(raw: String): List<String> =
        raw.split(',', '\n').map(String::trim).filter(String::isNotEmpty)

    private val WORD_EDGE = "(?iu)(?<![\\p{L}\\p{N}_])(?:%s)(?![\\p{L}\\p{N}_])"
    private val PUNCT_OR_SPACE = Regex("[\\p{Punct}\\s]+")

    /** True when a single group's text must be ignored by translation/overlay. */
    fun isIgnoredText(
        text: String,
        maxCharsNoPunctuation: Int,
        ignoredWords: String,
    ): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        val terms = parseIgnoredWords(ignoredWords)
        if (terms.isNotEmpty()) {
            val pattern = Regex(WORD_EDGE.format(terms.joinToString("|") { Regex.escape(it) }))
            val withoutTerms = pattern.replace(trimmed, " ")
            // Ignore the whole block when it holds nothing but blocked names
            // and punctuation (e.g. "Yoosung", "Jumin Han:", "MAX SPEED!").
            if (withoutTerms.replace(PUNCT_OR_SPACE, "").isEmpty()) return true
        }
        val hasPunctuation = trimmed.any { it == '.' || it == ',' || it == '?' || it == '!' || it == '…' }
        return !hasPunctuation && trimmed.length <= maxCharsNoPunctuation
    }

    /** True when the group lies inside the configured top or bottom safe zone. */
    fun inSafeZone(
        bounds: Rect,
        frameHeight: Int,
        cropTop: Int,
        safeTopPercent: Int,
        safeBottomPercent: Int,
    ): Boolean {
        if (frameHeight <= 0) return false
        if (safeTopPercent <= 0 && safeBottomPercent <= 0) return false
        val centerY = bounds.centerY().toFloat() + cropTop
        val topLimit = frameHeight * (safeTopPercent.coerceIn(0, SAFE_ZONE_MAX_PERCENT) / 100f)
        val bottomLimit = frameHeight * (1f - safeBottomPercent.coerceIn(0, SAFE_ZONE_MAX_PERCENT) / 100f)
        return centerY < topLimit || centerY > bottomLimit
    }

    /**
     * Filter [result]'s groups. Returns the same instance when nothing was
     * dropped. When groups are dropped the result is re-indexed (full text,
     * segments and line group indices), so any reader translations keyed by
     * the old group index no longer line up and must be cancelled by the caller.
     */
    fun filterResult(
        result: OcrManager.OcrResult,
        params: Params,
        frameHeight: Int,
        cropTop: Int,
    ): OcrManager.OcrResult {
        if (!params.hasAnyRule || result.groups.isEmpty()) return result
        val kept = result.groups.filter { group ->
            if (inSafeZone(
                    group.bounds, frameHeight, cropTop,
                    params.safeTopPercent, params.safeBottomPercent,
                )
            ) {
                false
            } else if (params.enabled) {
                !isIgnoredText(group.text, params.maxCharsNoPunctuation, params.ignoredWords)
            } else {
                true
            }
        }
        if (kept.size == result.groups.size) return result
        if (kept.isEmpty()) {
            return result.copy(
                fullText = "",
                segments = emptyList(),
                groups = emptyList(),
                debugBoxes = null,
            )
        }
        val reindexed = kept.mapIndexed { gi, group ->
            group.copy(lines = group.lines.map { it.copy(groupIndex = gi) })
        }
        return result.copy(
            fullText = reindexed.joinToString(" ") { it.text }.trim(),
            segments = TextSegments.ofGroupTexts(reindexed.map { it.text }),
            groups = reindexed,
        )
    }
}
