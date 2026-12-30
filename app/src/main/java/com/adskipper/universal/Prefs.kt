package com.adskipper.universal

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    private val sp: SharedPreferences by lazy {
        App.instance.getSharedPreferences("ad_skipper", Context.MODE_PRIVATE)
    }

    var threshold: Int
        get() = sp.getInt("threshold", 68)
        set(v) { sp.edit().putInt("threshold", v).apply() }

    var timeoutSec: Int
        get() = sp.getInt("timeout", 90)
        set(v) { sp.edit().putInt("timeout", v).apply() }

    var maxTaps: Int
        get() = sp.getInt("maxTaps", 8)
        set(v) { sp.edit().putInt("maxTaps", v).apply() }

    var idleSec: Int
        get() = sp.getInt("idleSec", 1)
        set(v) { sp.edit().putInt("idleSec", v).apply() }

    var testMode: Boolean
        get() = sp.getBoolean("testMode", true)
        set(v) { sp.edit().putBoolean("testMode", v).apply() }

    var showMenu: Boolean
        get() = sp.getBoolean("showMenu", true)
        set(v) { sp.edit().putBoolean("showMenu", v).apply() }

    var opacity: Int
        get() = sp.getInt("opacity", 90)
        set(v) { sp.edit().putInt("opacity", v).apply() }

    var menuX: Int
        get() = sp.getInt("menuX", 24)
        set(v) { sp.edit().putInt("menuX", v).apply() }

    var menuY: Int
        get() = sp.getInt("menuY", 260)
        set(v) { sp.edit().putInt("menuY", v).apply() }

    var menuExpanded: Boolean
        get() = sp.getBoolean("menuExpanded", true)
        set(v) { sp.edit().putBoolean("menuExpanded", v).apply() }

    val idleMs: Long get() = idleSec.coerceAtLeast(1) * 1000L
    val activeMs: Long = 260L
}
