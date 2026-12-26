package com.adskipper.universal

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DebugLog {
    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun add(msg: String) {
        synchronized(this) {
            lines.add(fmt.format(Date()) + " " + msg)
            while (lines.size > 150) lines.removeAt(0)
        }
        Engine.notifyChanged()
    }

    fun dump(n: Int = 40): String = synchronized(this) {
        if (lines.isEmpty()) "(empty)" else lines.takeLast(n).joinToString("\n")
    }

    fun clear() {
        synchronized(this) { lines.clear() }
        Engine.notifyChanged()
    }
}
