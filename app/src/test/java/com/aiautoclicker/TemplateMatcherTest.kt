package com.aiautoclicker

import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.TemplateMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateMatcherTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun createSkipIcon(w: Int, h: Int, fg: Int, bg: Int): IntArray {
        val arr = IntArray(w * h) { bg }
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Draw right-pointing triangle + vertical bar (|>)
                val inTriangle = x in (w / 5)..(w * 3 / 5) &&
                    y >= h / 4 + ((x - w / 5) * h / 4) / (w * 2 / 5) &&
                    y <= h * 3 / 4 - ((x - w / 5) * h / 4) / (w * 2 / 5)
                val inBar = x in (w * 2 / 3)..(w * 3 / 4) && y in (h / 4)..(h * 3 / 4)
                if (inTriangle || inBar) arr[y * w + x] = fg
            }
        }
        return arr
    }

    @Test
    fun findsDistinctIconTemplateWithBrightnessShift() {
        val tplW = 36
        val tplH = 28
        val tplPixels = createSkipIcon(tplW, tplH, rgb(255, 255, 255), rgb(25, 25, 25))
        val screenW = 200
        val screenH = 140
        val screenPixels = IntArray(screenW * screenH) { rgb(18, 22, 30) }

        // Place slightly dimmer copy at (140, 24)
        val iconDark = createSkipIcon(tplW, tplH, rgb(210, 210, 210), rgb(45, 45, 45))
        for (y in 0 until tplH) {
            for (x in 0 until tplW) {
                screenPixels[(24 + y) * screenW + (140 + x)] = iconDark[y * tplW + x]
            }
        }

        val res = TemplateMatcher.match(
            screen = PixelFrame(screenW, screenH, screenPixels),
            template = PixelFrame(tplW, tplH, tplPixels),
            threshold = 0.85f,
            scales = floatArrayOf(1.0f)
        )

        assertTrue("Expected icon template match, got: ${res.reason}", res.matched)
        assertTrue(res.bounds != null)
        assertTrue(kotlin.math.abs(res.bounds!!.left - 140) <= 2)
        assertTrue(kotlin.math.abs(res.bounds!!.top - 24) <= 2)
    }

    @Test
    fun rejectsBlankFlatTemplate() {
        val tpl = PixelFrame(24, 24, IntArray(24 * 24) { rgb(50, 50, 50) })
        val screen = PixelFrame(120, 120, IntArray(120 * 120) { rgb(50, 50, 50) })
        val res = TemplateMatcher.match(screen, tpl, threshold = 0.85f)
        assertFalse(res.matched)
    }

    @Test
    fun rejectsAmbiguousIdenticalIcons() {
        val tplW = 32
        val tplH = 24
        val icon = createSkipIcon(tplW, tplH, rgb(255, 255, 255), rgb(20, 20, 20))
        val screenW = 200
        val screenH = 120
        val screenPixels = IntArray(screenW * screenH) { rgb(15, 15, 15) }

        for ((ox, oy) in listOf(20 to 20, 140 to 70)) {
            for (y in 0 until tplH) {
                for (x in 0 until tplW) {
                    screenPixels[(oy + y) * screenW + (ox + x)] = icon[y * tplW + x]
                }
            }
        }

        val res = TemplateMatcher.match(
            screen = PixelFrame(screenW, screenH, screenPixels),
            template = PixelFrame(tplW, tplH, icon),
            threshold = 0.85f,
            scales = floatArrayOf(1.0f)
        )

        assertFalse(res.matched)
        assertEquals(true, res.ambiguous)
    }
}
