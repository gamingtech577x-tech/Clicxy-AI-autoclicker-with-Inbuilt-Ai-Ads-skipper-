package com.aiautoclicker.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.aiautoclicker.core.HighlightBox
import com.aiautoclicker.util.DisplayHelper

/**
 * Non-touchable overlay drawing candidate rectangles for OCR Test Mode, active OCR hits,
 * ambiguous matches, and Auto Skip detection previews.
 */
class HighlightOverlayView(context: Context) : View(context) {

    private var boxes: List<HighlightBox> = emptyList()
    private val density = context.resources.displayMetrics.density

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 8, 8, 10)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8F5EC")
        textSize = 11.5f * density
        isFakeBoldText = true
    }

    private val dashEffect = DashPathEffect(floatArrayOf(10f * density, 6f * density), 0f)
    private val rectF = RectF()
    private val badgeRect = RectF()
    private val pad = DisplayHelper.dpToPx(context, 4f).toFloat()

    fun setBoxes(newBoxes: List<HighlightBox>) {
        boxes = newBoxes
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (box in boxes) {
            val baseColor = when {
                box.isAmbiguous -> Color.rgb(245, 176, 65) // Warm amber
                box.isAutoSkip -> androidx.core.content.ContextCompat.getColor(context, com.aiautoclicker.R.color.gold_primary)
                box.isTestMode -> androidx.core.content.ContextCompat.getColor(context, com.aiautoclicker.R.color.gold_bright)
                else -> Color.rgb(56, 189, 248)            // Sky blue active highlight
            }
            strokePaint.color = baseColor
            strokePaint.pathEffect = if (box.isTestMode) dashEffect else null
            fillPaint.color = Color.argb(46, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))

            rectF.set(
                box.rect.left.toFloat(),
                box.rect.top.toFloat(),
                box.rect.right.toFloat(),
                box.rect.bottom.toFloat()
            )
            canvas.drawRoundRect(rectF, 6f * density, 6f * density, fillPaint)
            canvas.drawRoundRect(rectF, 6f * density, 6f * density, strokePaint)

            if (box.label.isNotEmpty()) {
                val tw = labelPaint.measureText(box.label)
                val th = labelPaint.fontMetrics.let { it.descent - it.ascent }
                val bx = rectF.left.coerceAtLeast(4f)
                val by = (rectF.top - th - pad * 2f - 4f).coerceAtLeast(4f)
                badgeRect.set(bx, by, bx + tw + pad * 2f, by + th + pad * 2f)
                canvas.drawRoundRect(badgeRect, 4f * density, 4f * density, labelBgPaint)
                canvas.drawText(
                    box.label,
                    badgeRect.left + pad,
                    badgeRect.bottom - pad - labelPaint.fontMetrics.descent,
                    labelPaint
                )
            }
        }
    }
}
