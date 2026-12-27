package com.aiautoclicker.util

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Applies system status bar, navigation bar, and display cutout padding so Android 15+
 * edge-to-edge rendering never hides headers or buttons behind the status bar.
 */
fun Activity.applySystemBarInsets(rootView: View) {
    val baseL = rootView.paddingLeft
    val baseT = rootView.paddingTop
    val baseR = rootView.paddingRight
    val baseB = rootView.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        v.setPadding(
            baseL + bars.left,
            baseT + bars.top,
            baseR + bars.right,
            baseB + bars.bottom
        )
        insets
    }
    ViewCompat.requestApplyInsets(rootView)
}
