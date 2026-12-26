package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin raw ARGB frame container so visual template matching works identically
 * on Android Bitmaps and in JVM unit tests.
 */
class PixelFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    init {
        require(width > 0 && height > 0) { "Frame dimensions must be positive" }
        require(pixels.size >= width * height) { "Pixel buffer too small" }
    }

    fun toGrayscale(): FloatArray {
        val out = FloatArray(width * height)
        for (i in 0 until width * height) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = 0.299f * r + 0.587f * g + 0.114f * b
        }
        return out
    }
}

data class TemplateMatchResult(
    val matched: Boolean,
    val bounds: PixelRect?,
    val confidence: Float,
    val ambiguous: Boolean = false,
    val reason: String
)

/**
 * Genuine visual template matcher for icon-only Skip buttons.
 *
 * Uses a two-stage pipeline:
 * 1. Coarse-to-fine zero-mean normalized cross-correlation (ZNCC) on downscaled grayscale buffers
 *    for illumination invariance and speed.
 * 2. Edge-magnitude (Sobel gradient) ZNCC verification at the top candidate peaks to distinguish
 *    real button shapes from similarly bright solid/blurred regions or unrelated icons.
 * 3. Ambiguity check rejecting multi-peak matches of nearly equal score.
 */
object TemplateMatcher {

    private const val MIN_TEMPLATE_STDDEV = 6.0f
    private const val AMBIGUITY_MARGIN = 0.04f

    fun match(
        screen: PixelFrame,
        template: PixelFrame,
        searchRegion: PixelRect? = null,
        threshold: Float = 0.85f,
        scales: FloatArray = floatArrayOf(0.8f, 0.9f, 1.0f, 1.1f, 1.25f)
    ): TemplateMatchResult {
        val clampedThreshold = threshold.coerceIn(0.55f, 0.99f)
        val region = (searchRegion ?: PixelRect(0, 0, screen.width, screen.height)).let {
            PixelRect(
                left = it.left.coerceIn(0, screen.width - 1),
                top = it.top.coerceIn(0, screen.height - 1),
                right = it.right.coerceIn(1, screen.width),
                bottom = it.bottom.coerceIn(1, screen.height)
            )
        }

        if (region.width() < 8 || region.height() < 8) {
            return TemplateMatchResult(false, null, 0f, reason = "Search region too small")
        }

        val tplGrayFull = template.toGrayscale()
        val tplStd = stddev(tplGrayFull)
        if (tplStd < MIN_TEMPLATE_STDDEV) {
            return TemplateMatchResult(false, null, 0f, reason = "Reference template lacks visual detail")
        }

        // Crop screen region once for efficiency
        val regW = region.width()
        val regH = region.height()
        val regGray = cropGrayscale(screen, region)
        val regEdges = sobelMagnitude(regGray, regW, regH)

        // Downscale factor for fast coarse search on large phone screens
        val maxTemplateDim = max(template.width, template.height)
        val workStep = when {
            maxTemplateDim >= 120 -> 3
            maxTemplateDim >= 64 -> 2
            else -> 1
        }

        val regWCoarse = max(1, regW / workStep)
        val regHCoarse = max(1, regH / workStep)
        val regGrayCoarse = downsample(regGray, regW, regH, workStep)

        var bestScore = -1f
        var secondBestScore = -1f
        var bestRect: PixelRect? = null

        for (scale in scales) {
            val scaledW = (template.width * scale).toInt()
            val scaledH = (template.height * scale).toInt()
            if (scaledW < 8 || scaledH < 8 || scaledW > regW || scaledH > regH) continue

            val tplScaled = resizeBilinear(tplGrayFull, template.width, template.height, scaledW, scaledH)
            val tplScaledEdges = sobelMagnitude(tplScaled, scaledW, scaledH)

            val twC = max(4, scaledW / workStep)
            val thC = max(4, scaledH / workStep)
            if (twC > regWCoarse || thC > regHCoarse) continue

            val tplCoarse = resizeBilinear(tplScaled, scaledW, scaledH, twC, thC)
            val tplCoarseStats = prepareTemplate(tplCoarse) ?: continue

            val stride = max(1, min(twC, thC) / 10)
            val coarsePeaks = mutableListOf<ScoredPos>()

            var y = 0
            while (y <= regHCoarse - thC) {
                var x = 0
                while (x <= regWCoarse - twC) {
                    val zncc = computeZncc(regGrayCoarse, regWCoarse, x, y, twC, thC, tplCoarseStats)
                    if (zncc >= clampedThreshold - 0.16f) {
                        coarsePeaks.add(ScoredPos(x * workStep, y * workStep, zncc))
                    }
                    x += stride
                }
                y += stride
            }

            if (coarsePeaks.isEmpty()) continue
            coarsePeaks.sortByDescending { it.score }

            // Non-maximum suppression on top coarse peaks
            val distinctPeaks = mutableListOf<ScoredPos>()
            for (p in coarsePeaks) {
                val close = distinctPeaks.any {
                    abs(it.x - p.x) < scaledW * 0.5f && abs(it.y - p.y) < scaledH * 0.5f
                }
                if (!close) {
                    distinctPeaks.add(p)
                    if (distinctPeaks.size >= 5) break
                }
            }

            val tplStats = prepareTemplate(tplScaled) ?: continue
            val tplEdgeStats = prepareTemplate(tplScaledEdges)

            // Refine each distinct peak at full resolution + edge verification
            for (peak in distinctPeaks) {
                val refinePad = workStep + stride * workStep
                val startX = (peak.x - refinePad).coerceIn(0, regW - scaledW)
                val endX = (peak.x + refinePad).coerceIn(0, regW - scaledW)
                val startY = (peak.y - refinePad).coerceIn(0, regH - scaledH)
                val endY = (peak.y + refinePad).coerceIn(0, regH - scaledH)
                val fineStep = if (workStep > 1) 2 else 1

                var localBest = -1f
                var localBestX = startX
                var localBestY = startY

                var fy = startY
                while (fy <= endY) {
                    var fx = startX
                    while (fx <= endX) {
                        val s = computeZncc(regGray, regW, fx, fy, scaledW, scaledH, tplStats)
                        if (s > localBest) {
                            localBest = s
                            localBestX = fx
                            localBestY = fy
                        }
                        fx += fineStep
                    }
                    fy += fineStep
                }

                // Combine luminance ZNCC (65%) + Sobel edge ZNCC (35%) to reject false matches
                val combined = if (tplEdgeStats != null) {
                    val edgeScore = computeZncc(
                        regEdges,
                        regW,
                        localBestX,
                        localBestY,
                        scaledW,
                        scaledH,
                        tplEdgeStats
                    ).coerceAtLeast(0f)
                    if (edgeScore < 0.45f) {
                        // Shape edges strongly disagree — reject!
                        localBest * 0.5f
                    } else {
                        0.65f * localBest + 0.35f * edgeScore
                    }
                } else {
                    localBest
                }

                val candidateRect = PixelRect(
                    left = region.left + localBestX,
                    top = region.top + localBestY,
                    right = region.left + localBestX + scaledW,
                    bottom = region.top + localBestY + scaledH
                )

                if (combined > bestScore) {
                    if (bestRect != null && bestRect.iou(candidateRect) < 0.3f) {
                        secondBestScore = max(secondBestScore, bestScore)
                    }
                    bestScore = combined
                    bestRect = candidateRect
                } else if (bestRect == null || bestRect.iou(candidateRect) < 0.3f) {
                    secondBestScore = max(secondBestScore, combined)
                }
            }
        }

        val finalRect = bestRect
        if (finalRect == null || bestScore < clampedThreshold) {
            return TemplateMatchResult(
                matched = false,
                bounds = finalRect,
                confidence = bestScore.coerceIn(0f, 1f),
                reason = "Best template confidence ${"%.0f".format(bestScore.coerceAtLeast(0f) * 100)}% < ${(clampedThreshold * 100).toInt()}%"
            )
        }

        if (secondBestScore >= clampedThreshold && (bestScore - secondBestScore) < AMBIGUITY_MARGIN) {
            return TemplateMatchResult(
                matched = false,
                bounds = finalRect,
                confidence = bestScore.coerceIn(0f, 1f),
                ambiguous = true,
                reason = "Multiple similar icon matches found (${"%.0f".format(bestScore * 100)}% vs ${"%.0f".format(secondBestScore * 100)}%)"
            )
        }

        return TemplateMatchResult(
            matched = true,
            bounds = finalRect,
            confidence = bestScore.coerceIn(0f, 1f),
            reason = "Visual template matched (${"%.0f".format(bestScore * 100)}%)"
        )
    }

    private data class ScoredPos(val x: Int, val y: Int, val score: Float)

    private class PreparedTemplate(
        val zeroMean: FloatArray,
        val norm: Float
    )

    private fun prepareTemplate(data: FloatArray): PreparedTemplate? {
        if (data.isEmpty()) return null
        var sum = 0.0
        for (v in data) sum += v
        val mean = (sum / data.size).toFloat()
        val zm = FloatArray(data.size)
        var normSq = 0.0
        for (i in data.indices) {
            val d = data[i] - mean
            zm[i] = d
            normSq += (d * d).toDouble()
        }
        val norm = sqrt(normSq).toFloat()
        if (norm < 1e-3f) return null
        return PreparedTemplate(zm, norm)
    }

    private fun computeZncc(
        image: FloatArray,
        imgW: Int,
        startX: Int,
        startY: Int,
        tw: Int,
        th: Int,
        tpl: PreparedTemplate
    ): Float {
        val count = tw * th
        var sum = 0.0
        for (ty in 0 until th) {
            val rowOffset = (startY + ty) * imgW + startX
            for (tx in 0 until tw) {
                sum += image[rowOffset + tx]
            }
        }
        val mean = (sum / count).toFloat()

        var num = 0.0
        var imgNormSq = 0.0
        var idx = 0
        for (ty in 0 until th) {
            val rowOffset = (startY + ty) * imgW + startX
            for (tx in 0 until tw) {
                val d = image[rowOffset + tx] - mean
                num += (d * tpl.zeroMean[idx]).toDouble()
                imgNormSq += (d * d).toDouble()
                idx++
            }
        }
        val denom = sqrt(imgNormSq).toFloat() * tpl.norm
        if (denom < 1e-3f) return 0f
        return (num / denom).toFloat()
    }

    private fun cropGrayscale(frame: PixelFrame, region: PixelRect): FloatArray {
        val w = region.width()
        val h = region.height()
        val out = FloatArray(w * h)
        var outIdx = 0
        for (y in region.top until region.bottom) {
            val row = y * frame.width
            for (x in region.left until region.right) {
                val c = frame.pixels[row + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[outIdx++] = 0.299f * r + 0.587f * g + 0.114f * b
            }
        }
        return out
    }

    private fun downsample(src: FloatArray, w: Int, h: Int, step: Int): FloatArray {
        if (step <= 1) return src
        val nw = max(1, w / step)
        val nh = max(1, h / step)
        val out = FloatArray(nw * nh)
        for (y in 0 until nh) {
            val sy = min(h - 1, y * step)
            for (x in 0 until nw) {
                val sx = min(w - 1, x * step)
                out[y * nw + x] = src[sy * w + sx]
            }
        }
        return out
    }

    private fun resizeBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        if (sw == dw && sh == dh) return src
        val out = FloatArray(dw * dh)
        val xRatio = if (dw > 1) (sw - 1).toFloat() / (dw - 1) else 0f
        val yRatio = if (dh > 1) (sh - 1).toFloat() / (dh - 1) else 0f
        for (y in 0 until dh) {
            val gy = y * yRatio
            val y0 = gy.toInt().coerceIn(0, sh - 1)
            val y1 = min(sh - 1, y0 + 1)
            val wy = gy - y0
            for (x in 0 until dw) {
                val gx = x * xRatio
                val x0 = gx.toInt().coerceIn(0, sw - 1)
                val x1 = min(sw - 1, x0 + 1)
                val wx = gx - x0
                val p00 = src[y0 * sw + x0]
                val p10 = src[y0 * sw + x1]
                val p01 = src[y1 * sw + x0]
                val p11 = src[y1 * sw + x1]
                val top = p00 + (p10 - p00) * wx
                val bot = p01 + (p11 - p01) * wx
                out[y * dw + x] = top + (bot - top) * wy
            }
        }
        return out
    }

    private fun sobelMagnitude(gray: FloatArray, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        if (w < 3 || h < 3) return out
        for (y in 1 until h - 1) {
            val r0 = (y - 1) * w
            val r1 = y * w
            val r2 = (y + 1) * w
            for (x in 1 until w - 1) {
                val gx = -gray[r0 + x - 1] + gray[r0 + x + 1] -
                    2f * gray[r1 + x - 1] + 2f * gray[r1 + x + 1] -
                    gray[r2 + x - 1] + gray[r2 + x + 1]
                val gy = -gray[r0 + x - 1] - 2f * gray[r0 + x] - gray[r0 + x + 1] +
                    gray[r2 + x - 1] + 2f * gray[r2 + x] + gray[r2 + x + 1]
                out[r1 + x] = sqrt(gx * gx + gy * gy)
            }
        }
        return out
    }

    private fun stddev(values: FloatArray): Float {
        if (values.isEmpty()) return 0f
        var sum = 0.0
        for (v in values) sum += v
        val mean = sum / values.size
        var varSum = 0.0
        for (v in values) {
            val d = v - mean
            varSum += d * d
        }
        return sqrt(varSum / values.size).toFloat()
    }
}
