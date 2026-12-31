package com.aiautoclicker.automation

import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.engine.OcrElement
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.TemplateMatcher
import com.aiautoclicker.engine.TextMatcher
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Pure-Kotlin Dynamic Element Tracker (Feature 1).
 *
 * Re-identifies UI targets across layout shifts, scrolling, and screen resolutions using:
 * - Multi-mode OCR text matching (EXACT / PARTIAL / APPROXIMATE, case-sensitive optional)
 * - Image template matching via existing [TemplateMatcher] (ZNCC + Sobel edge verification)
 * - Spatial continuity bonus (distance / IoU vs previous normalized bounding box)
 * - Strict multi-target ambiguity detection: if 2+ non-overlapping candidates match closely,
 *   returns [TrackResult.Ambiguous] so the user chooses rather than blindly clicking one.
 */
object DynamicElementTracker {

    private const val AMBIGUITY_CONF_MARGIN = 0.05f

    fun toNormalized(rect: PixelRect, screenW: Int, screenH: Int): NormalizedRect {
        val sw = max(1, screenW).toFloat()
        val sh = max(1, screenH).toFloat()
        return NormalizedRect(
            left = rect.left / sw,
            top = rect.top / sh,
            right = rect.right / sw,
            bottom = rect.bottom / sh
        ).clamped()
    }

    fun toPixels(norm: NormalizedRect, screenW: Int, screenH: Int): PixelRect {
        val c = norm.clamped()
        return PixelRect(
            left = (c.left * screenW).toInt(),
            top = (c.top * screenH).toInt(),
            right = (c.right * screenW).toInt(),
            bottom = (c.bottom * screenH).toInt()
        )
    }

    fun trackByOcr(
        target: TrackedTarget,
        elements: List<OcrElement>,
        screenW: Int,
        screenH: Int,
        excludedRects: List<PixelRect> = emptyList()
    ): TrackResult {
        val rawQuery = target.textQuery.trim()
        if (rawQuery.isEmpty()) return TrackResult.NotFound("Target text query is empty")
        if (elements.isEmpty()) return TrackResult.NotFound("No OCR elements on screen")

        val searchRegion = target.region?.let { toPixels(it, screenW, screenH) }
        val filtered = elements.filter { el ->
            el.text.isNotBlank() &&
                !el.bounds.isEmpty() &&
                (searchRegion == null || searchRegion.containsPoint(el.bounds.centerX(), el.bounds.centerY())) &&
                excludedRects.none { ex -> el.bounds.iou(ex) >= 0.35f }
        }
        if (filtered.isEmpty()) {
            return TrackResult.NotFound("No visible text inside target region")
        }

        val phrases = rawQuery.split(',', '\n', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(rawQuery) }

        val spans = TextMatcher.buildSpans(filtered, maxWordsPerSpan = 6)
        val rawHits = ArrayList<TrackCandidate>()
        val minPct = (target.minConfidence.coerceIn(0.45f, 1.0f)) * 100f

        for (span in spans) {
            val candText = span.text.trim()
            if (candText.isEmpty()) continue
            var bestScore = 0f
            var matchedPhrase = ""
            for (phrase in phrases) {
                val s = scoreTextMatch(
                    query = phrase,
                    candidate = candText,
                    mode = target.matchMode,
                    caseSensitive = target.caseSensitive
                )
                if (s > bestScore) {
                    bestScore = s
                    matchedPhrase = phrase
                }
            }
            if (bestScore >= minPct) {
                val norm = toNormalized(span.bounds, screenW, screenH)
                val baseConf = (bestScore / 100f).coerceIn(0f, 1f)
                rawHits.add(
                    TrackCandidate(
                        label = candText,
                        rect = span.bounds,
                        normRect = norm,
                        confidence = baseConf,
                        method = TrackingMethod.OCR_TEXT,
                        reason = "${target.matchMode.label} match for '$matchedPhrase' (${bestScore.toInt()}%)"
                    )
                )
            }
        }

        if (rawHits.isEmpty()) {
            return TrackResult.NotFound("Target '${target.name}' not found on screen")
        }

        // Deduplicate overlapping spans (prefer highest score, then tightest bounding box)
        val deduped = deduplicateCandidates(rawHits)
        return resolveBestCandidate(target, deduped, screenW, screenH)
    }

    fun trackByTemplate(
        target: TrackedTarget,
        screen: PixelFrame,
        template: PixelFrame,
        screenW: Int,
        screenH: Int,
        scaleX: Float = screenW.toFloat() / max(1, screen.width),
        scaleY: Float = screenH.toFloat() / max(1, screen.height)
    ): TrackResult {
        val searchRegion = target.region?.let { norm ->
            val real = toPixels(norm, screenW, screenH)
            PixelRect(
                left = (real.left / scaleX).toInt().coerceIn(0, screen.width - 1),
                top = (real.top / scaleY).toInt().coerceIn(0, screen.height - 1),
                right = (real.right / scaleX).toInt().coerceIn(1, screen.width),
                bottom = (real.bottom / scaleY).toInt().coerceIn(1, screen.height)
            )
        }
        val match = TemplateMatcher.match(
            screen = screen,
            template = template,
            searchRegion = searchRegion,
            threshold = target.minConfidence.coerceIn(0.55f, 0.99f)
        )
        if (!match.matched || match.bounds == null) {
            return if (match.ambiguous) {
                TrackResult.Ambiguous(emptyList(), match.reason)
            } else {
                TrackResult.NotFound(match.reason)
            }
        }
        val realRect = PixelRect(
            left = (match.bounds.left * scaleX).toInt(),
            top = (match.bounds.top * scaleY).toInt(),
            right = (match.bounds.right * scaleX).toInt(),
            bottom = (match.bounds.bottom * scaleY).toInt()
        )
        val norm = toNormalized(realRect, screenW, screenH)
        val moved = hasMoved(target.lastNormRect, norm)
        return TrackResult.Found(
            candidate = TrackCandidate(
                label = target.name,
                rect = realRect,
                normRect = norm,
                confidence = match.confidence,
                method = TrackingMethod.IMAGE_TEMPLATE,
                reason = "Visual template match (${(match.confidence * 100).toInt()}%)"
            ),
            moved = moved
        )
    }

    fun trackManualRegion(
        target: TrackedTarget,
        screenW: Int,
        screenH: Int
    ): TrackResult {
        val norm = target.region ?: return TrackResult.NotFound("No manual region saved")
        val real = toPixels(norm, screenW, screenH)
        if (real.isEmpty()) return TrackResult.NotFound("Saved region is empty")
        return TrackResult.Found(
            candidate = TrackCandidate(
                label = target.name,
                rect = real,
                normRect = norm.clamped(),
                confidence = 1.0f,
                method = TrackingMethod.MANUAL_REGION,
                reason = "Manual region mapped to ${screenW}x${screenH}"
            ),
            moved = false
        )
    }

    fun scoreTextMatch(
        query: String,
        candidate: String,
        mode: TextMatchMode,
        caseSensitive: Boolean
    ): Float {
        val q = if (caseSensitive) query.trim() else TextMatcher.normalize(query)
        val c = if (caseSensitive) candidate.trim() else TextMatcher.normalize(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0f

        return when (mode) {
            TextMatchMode.EXACT -> if (c == q) 100f else 0f
            TextMatchMode.PARTIAL -> {
                if (c == q) 100f
                else if (c.contains(q)) {
                    val ratio = q.length.toFloat() / max(q.length, c.length).toFloat()
                    (82f + 18f * ratio).coerceIn(82f, 99f)
                } else 0f
            }
            TextMatchMode.APPROXIMATE -> {
                if (c == q) 100f
                else TextMatcher.similarityPercent(q, c)
            }
        }
    }

    fun hasMoved(previous: NormalizedRect?, current: NormalizedRect, threshold: Float = 0.03f): Boolean {
        if (previous == null) return false
        val dx = abs(previous.centerX() - current.centerX())
        val dy = abs(previous.centerY() - current.centerY())
        return hypot(dx.toDouble(), dy.toDouble()).toFloat() >= threshold
    }

    private fun resolveBestCandidate(
        target: TrackedTarget,
        candidates: List<TrackCandidate>,
        screenW: Int,
        screenH: Int
    ): TrackResult {
        if (candidates.size == 1) {
            val only = candidates.first()
            return TrackResult.Found(only, moved = hasMoved(target.lastNormRect, only.normRect))
        }

        // Compute spatial continuity score only when we have a prior confirmed location
        val prev = target.lastNormRect
        val ranked = candidates.map { c ->
            val spatialBonus = if (prev != null) {
                val dist = hypot(
                    (prev.centerX() - c.normRect.centerX()).toDouble(),
                    (prev.centerY() - c.normRect.centerY()).toDouble()
                ).toFloat()
                val proximity = (1f - (dist / 0.35f)).coerceIn(0f, 1f)
                0.08f * proximity
            } else 0f
            c to (c.confidence + spatialBonus)
        }.sortedByDescending { it.second }

        val top = ranked[0]
        val second = ranked[1]

        // If two distinct elements tie closely (even with spatial continuity), refuse to guess!
        if (abs(top.second - second.second) <= AMBIGUITY_CONF_MARGIN) {
            return TrackResult.Ambiguous(
                candidates = ranked.take(4).map { it.first },
                reason = "Found ${candidates.size} similar matches for '${target.name}' — please choose one"
            )
        }

        return TrackResult.Found(top.first, moved = hasMoved(prev, top.first.normRect))
    }

    private fun deduplicateCandidates(list: List<TrackCandidate>): List<TrackCandidate> {
        val sorted = list.sortedWith(
            compareByDescending<TrackCandidate> { it.confidence }
                .thenBy { it.rect.area() }
        )
        val out = ArrayList<TrackCandidate>()
        for (c in sorted) {
            val overlaps = out.any { existing ->
                existing.rect.iou(c.rect) >= 0.35f ||
                    existing.rect.containsPoint(c.rect.centerX(), c.rect.centerY()) ||
                    c.rect.containsPoint(existing.rect.centerX(), existing.rect.centerY())
            }
            if (!overlaps) out.add(c)
        }
        return out
    }
}
