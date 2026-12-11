package com.hoiekim.turnip.app

import android.content.Intent

/**
 * The launch arguments a UI test passes the app, standing in for iOS's `CommandLine.arguments`: the launching intent's
 * string-array extra [EXTRA] (`-noticesStay`, the screenshot harnesses' `-screenshot…` flags). Read once, as the
 * activity is created; empty for a launch from the home screen.
 */
object LaunchArguments {
    /** The intent extra the arguments come in. */
    const val EXTRA: String = "args"

    @Volatile
    var arguments: List<String> = emptyList()
        private set

    /** Takes the arguments [intent] carries, replacing any earlier launch's. */
    fun install(intent: Intent?) {
        arguments = intent?.getStringArrayExtra(EXTRA)?.toList().orEmpty()
    }

    fun contains(flag: String): Boolean = flag in arguments
}
