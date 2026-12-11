package com.hoiekim.turnip.app

import androidx.compose.runtime.Composable

// Release builds carry no screenshot harnesses, as iOS compiles them under `#if DEBUG` only: these are the debug
// source set's routing functions, doing nothing, so every launch shows `ContentView`.

/** Always `null`: there is no harness to show. */
internal fun harnessContent(): (@Composable () -> Unit)? = null

/** Nothing to warm up. */
internal fun warmUpHarnesses() = Unit
