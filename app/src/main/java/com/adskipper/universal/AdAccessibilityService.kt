package com.adskipper.universal

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Bridge delegating Universal Ad Skipper's accessibility access to Clicxy-AI-autoclicker's single
 * unified [com.aiautoclicker.service.AutoClickerAccessibilityService], so users only
 * need to enable Accessibility once for all Clicxy-AI-autoclicker features.
 */
class AdAccessibilityService(private val delegate: AccessibilityService) {

    val windows: List<AccessibilityWindowInfo>?
        get() = delegate.windows

    val rootInActiveWindow: AccessibilityNodeInfo?
        get() = delegate.rootInActiveWindow

    val packageName: String
        get() = delegate.packageName

    /** Taps one screen coordinate with a short real touch gesture. Returns true if Android completed it. */
    suspend fun tap(x: Int, y: Int): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Boolean> { cont ->
            val path = Path()
            path.moveTo(x.toFloat(), y.toFloat())
            val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val started = delegate.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!started && cont.isActive) cont.resume(false)
        }
    }

    fun performBack(): Boolean = runCatching {
        delegate.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }.getOrDefault(false)

    companion object {
        @Volatile var instance: AdAccessibilityService? = null
        @Volatile var lastPkg: String = ""
        @Volatile var lastClass: String = ""

        fun attach(service: AccessibilityService) {
            instance = AdAccessibilityService(service)
            DebugLog.add("Accessibility service connected")
            Engine.notifyChanged()
        }

        fun detach() {
            instance = null
            Engine.notifyChanged()
        }

        fun onWindowStateChanged(pkg: String, cls: String) {
            lastPkg = pkg
            lastClass = cls
            Engine.onWindowChanged(pkg, cls)
        }
    }
}
