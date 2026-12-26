package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class OcrElement(
    val text: String,
    val bounds: PixelRect
)

data class TextMatchCandidate(
    val text: String,
    val normalizedText: String,
    val bounds: PixelRect,
    val similarity: Float,
    val isExact: Boolean
)

sealed class TextMatchResult {
    data class Matched(val candidate: TextMatchCandidate) : TextMatchResult()
    data class Ambiguous(val candidates: List<TextMatchCandidate>) : TextMatchResult()
    data class NoMatch(
        val bestCandidate: TextMatchCandidate? = null,
        val reason: String = "No matching text found"
    ) : TextMatchResult()
}

object TextMatcher {

    private val whitespaceRegex = Regex("\\s+")
    private val nonWordEdgeRegex = Regex("^[\\p{Punct}\\s]+|[\\p{Punct}\\s]+$")
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

    fun normalize(input: String): String {
        if (input.isBlank()) return ""
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val noMarks = diacriticsRegex.replace(decomposed, "")
        return noMarks
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u00A0', ' ')
            .lowercase()
            .replace(nonWordEdgeRegex, "")
            .replace(whitespaceRegex, " ")
            .trim()
    }

    /**
     * Returns similarity score in [0f, 100f] using normalized Levenshtein distance.
     */
    fun similarityPercent(a: String, b: String): Float {
        val na = normalize(a)
        val nb = normalize(b)
        if (na.isEmpty() && nb.isEmpty()) return 100f
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na == nb) return 100f
        val dist = levenshteinDistance(na, nb)
        val maxLen = max(na.length, nb.length)
        return ((1f - dist.toFloat() / maxLen.toFloat()) * 100f).coerceIn(0f, 100f)
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n]
    }

    /**
     * Merges nearby horizontally aligned OCR elements into multi-word spans so text split
     * across separate OCR elements (e.g. ["Tap", "Here"] or ["Skip", "Ad"]) can still match.
     */
    fun buildSpans(elements: List<OcrElement>, maxWordsPerSpan: Int = 6): List<OcrElement> {
        if (elements.isEmpty()) return emptyList()
        val spans = ArrayList<OcrElement>(elements.size * 2)
        spans.addAll(elements)

        // Group elements into horizontal lines based on vertical overlap / center proximity
        val sortedByTop = elements
            .filter { it.text.isNotBlank() && !it.bounds.isEmpty() }
            .sortedWith(compareBy({ it.bounds.centerY() }, { it.bounds.left }))

        val lines = mutableListOf<MutableList<OcrElement>>()
        for (el in sortedByTop) {
            val line = lines.firstOrNull { existingLine ->
                val ref = existingLine.last()
                val avgHeight = max(12, (ref.bounds.height() + el.bounds.height()) / 2)
                abs(ref.bounds.centerY() - el.bounds.centerY()) <= avgHeight * 0.65f
            }
            if (line != null) {
                line.add(el)
            } else {
                lines.add(mutableListOf(el))
            }
        }

        for (line in lines) {
            line.sortBy { it.bounds.left }
            for (start in line.indices) {
                var combinedText = line[start].text.trim()
                var left = line[start].bounds.left
                var top = line[start].bounds.top
                var right = line[start].bounds.right
                var bottom = line[start].bounds.bottom
                var prevEl = line[start]

                val endLimit = min(line.size, start + maxWordsPerSpan)
                for (end in start + 1 until endLimit) {
                    val next = line[end]
                    val avgH = max(12, (prevEl.bounds.height() + next.bounds.height()) / 2)
                    val gap = next.bounds.left - prevEl.bounds.right
                    // Only merge adjacent elements with a reasonable horizontal word gap
                    if (gap > avgH * 2.5f || gap < -avgH) break

                    combinedText = "$combinedText ${next.text.trim()}"
                    left = min(left, next.bounds.left)
                    top = min(top, next.bounds.top)
                    right = max(right, next.bounds.right)
                    bottom = max(bottom, next.bounds.bottom)
                    prevEl = next

                    spans.add(
                        OcrElement(
                            text = combinedText,
                            bounds = PixelRect(left, top, right, bottom)
                        )
                    )
                }
            }
        }
        return spans
    }

    /**
     * Reads combined text strictly inside [targetRect] in natural reading order.
     */
    fun extractTextInRect(elements: List<OcrElement>, targetRect: PixelRect): String {
        val inside = elements.filter { el ->
            el.text.isNotBlank() &&
                (targetRect.containsPoint(el.bounds.centerX(), el.bounds.centerY()) ||
                    el.bounds.area() > 0 && el.bounds.overlapArea(targetRect).toFloat() / el.bounds.area() >= 0.5f)
        }
        if (inside.isEmpty()) return ""
        val sorted = inside.sortedWith(compareBy({ it.bounds.top / 16 }, { it.bounds.left }))
        return sorted.joinToString(" ") { it.text.trim() }.replace(whitespaceRegex, " ").trim()
    }

    /**
     * Finds the best match for [targetText] across [screenElements], excluding any elements
     * overlapping [excludedRects] (target area + app overlays).
     *
     * Prefers exact normalized matches. Requires score >= [thresholdPercent].
     * If two or more non-overlapping candidates are tied (within 0.5%), returns [TextMatchResult.Ambiguous]
     * and never clicks.
     */
    fun findMatch(
        targetText: String,
        screenElements: List<OcrElement>,
        excludedRects: List<PixelRect>,
        thresholdPercent: Int = 99
    ): TextMatchResult {
        val normalizedTarget = normalize(targetText)
        if (normalizedTarget.isEmpty()) {
            return TextMatchResult.NoMatch(reason = "Target text is empty")
        }

        val threshold = thresholdPercent.coerceIn(50, 100).toFloat()
        val filtered = screenElements.filter { el ->
            el.text.isNotBlank() &&
                !el.bounds.isEmpty() &&
                !GeometryUtils.overlapsAnySignificantly(el.bounds, excludedRects)
        }
        if (filtered.isEmpty()) {
            return TextMatchResult.NoMatch(reason = "No visible OCR text outside excluded areas")
        }

        val spans = buildSpans(filtered)
        val scored = ArrayList<TextMatchCandidate>(spans.size)

        for (span in spans) {
            val normCand = normalize(span.text)
            if (normCand.isEmpty()) continue
            val isExact = normCand == normalizedTarget
            val score = if (isExact) 100f else similarityPercent(normalizedTarget, normCand)
            scored.add(
                TextMatchCandidate(
                    text = span.text.trim(),
                    normalizedText = normCand,
                    bounds = span.bounds,
                    similarity = score,
                    isExact = isExact
                )
            )
        }

        if (scored.isEmpty()) {
            return TextMatchResult.NoMatch(reason = "No valid OCR candidates")
        }

        val exactMatches = deduplicateOverlapping(
            scored.filter { it.isExact }
                .sortedBy { it.bounds.area() }
        )

        if (exactMatches.size == 1) {
            return TextMatchResult.Matched(exactMatches.first())
        }
        if (exactMatches.size > 1) {
            return TextMatchResult.Ambiguous(exactMatches)
        }

        val passing = deduplicateOverlapping(
            scored.filter { it.similarity >= threshold }
                .sortedWith(
                    compareByDescending<TextMatchCandidate> { it.similarity }
                        .thenBy { abs(it.normalizedText.length - normalizedTarget.length) }
                )
        )

        if (passing.isEmpty()) {
            val best = scored.maxByOrNull { it.similarity }
            return TextMatchResult.NoMatch(
                bestCandidate = best,
                reason = "Best similarity ${"%.1f".format(best?.similarity ?: 0f)}% < ${threshold.toInt()}%"
            )
        }

        if (passing.size == 1) {
            return TextMatchResult.Matched(passing.first())
        }

        val topScore = passing.first().similarity
        val closeTies = passing.filter { topScore - it.similarity <= 0.5f }
        return if (closeTies.size > 1) {
            TextMatchResult.Ambiguous(closeTies)
        } else {
            TextMatchResult.Matched(passing.first())
        }
    }

    /**
     * Collapses overlapping spans (e.g. a single word and its surrounding line) so the same
     * physical text element doesn't create a false ambiguity against itself.
     */
    private fun deduplicateOverlapping(sorted: List<TextMatchCandidate>): List<TextMatchCandidate> {
        val kept = mutableListOf<TextMatchCandidate>()
        for (cand in sorted) {
            val overlapsExisting = kept.any { existing ->
                existing.bounds.iou(cand.bounds) >= 0.35f ||
                    existing.bounds.containsPoint(cand.bounds.centerX(), cand.bounds.centerY()) ||
                    cand.bounds.containsPoint(existing.bounds.centerX(), existing.bounds.centerY())
            }
            if (!overlapsExisting) {
                kept.add(cand)
            }
        }
        return kept
    }
}
