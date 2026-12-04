package com.namvunhatle.metroidairdrop

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Engine.init(this)
        // If we crash while AirDrop mode is on, put the stock driver and Wi-Fi back before dying.
        // (A root-side watchdog does the same if the process is killed without running this.)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { Engine.emergencyRestoreBlocking() }
            prev?.uncaughtException(t, e)
        }
    }
}
