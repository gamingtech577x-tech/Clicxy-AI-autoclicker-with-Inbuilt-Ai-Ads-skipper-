package com.aiautoclicker.util

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowInsets
import android.view.WindowManager

data class ScreenMetricsInfo(
    val width: Int,
    val height: Int,
    val densityDpi: Int,
    val rotation: Int,
    val usableBounds: Rect
)

object DisplayHelper {

    fun getMetrics(context: Context): ScreenMetricsInfo {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics = wm.currentWindowMetrics
            val bounds = windowMetrics.bounds
            val insets = windowMetrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val usable = Rect(
                bounds.left + insets.left,
                bounds.top + insets.top,
                bounds.right - insets.right,
                bounds.bottom - insets.bottom
            )
            val rotation = runCatching {
                context.display?.rotation ?: Surface.ROTATION_0
            }.getOrDefault(Surface.ROTATION_0)
            ScreenMetricsInfo(
                width = bounds.width().coerceAtLeast(1),
                height = bounds.height().coerceAtLeast(1),
                densityDpi = context.resources.displayMetrics.densityDpi,
                rotation = rotation,
                usableBounds = usable
            )
        } else {
            @Suppress("DEPRECATION")
            val dm = DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
            @Suppress("DEPRECATION")
            val rotation = wm.defaultDisplay.rotation
            val statusBarH = getBarHeight(context, "status_bar_height")
            val navBarH = getBarHeight(context, "navigation_bar_height")
            val usable = Rect(0, statusBarH, dm.widthPixels, (dm.heightPixels - navBarH).coerceAtLeast(statusBarH + 100))
            ScreenMetricsInfo(
                width = dm.widthPixels.coerceAtLeast(1),
                height = dm.heightPixels.coerceAtLeast(1),
                densityDpi = dm.densityDpi,
                rotation = rotation,
                usableBounds = usable
            )
        }
    }

    private fun getBarHeight(context: Context, name: String): Int {
        val resId = context.resources.getIdentifier(name, "dimen", "android")
        return if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
    }

    fun dpToPx(context: Context, dp: Float): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }
}
