package com.adskipper.universal

import android.app.Application

/**
 * Shared application context holder for the Universal Ad Skipper module.
 * Initialized by Cliski's main Application class so both features run in one app process.
 */
object App {
    lateinit var instance: Application
        private set

    fun init(application: Application) {
        instance = application
    }
}
