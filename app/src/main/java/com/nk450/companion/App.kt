// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            AppLog.log("[CRASH] thread=${t.name} ${e.stackTraceToString()}")
            previous?.uncaughtException(t, e)
        }
    }
}
