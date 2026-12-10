package com.example

import android.app.Application
import com.example.diagnostics.CrashFileLogger

class IQTradingApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashFileLogger.install(this)
    }
}
