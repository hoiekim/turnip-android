package com.hoiekim.turnip.app

import android.app.Application
import com.hoiekim.turnip.foundation.AppEnvironment

/** Process start, the counterpart of `TurnipApp.init()`. */
class TurnipApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppEnvironment.install(this)
    }
}
