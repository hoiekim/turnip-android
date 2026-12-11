package com.hoiekim.turnip.uitests

/** Clip List's tile for clip [number], counted from 1. */
fun HarnessApp.clipTile(number: Int): Element = descendants("clip-tile-$number")

/**
 * Opens Name Clips the way the app does, from a harness that lands on Clip List: taps clip [atClip]'s tile and waits
 * for Name Clips' counter, "`atClip` of `of`". Returns whether it got there.
 */
fun HarnessApp.openNameClips(atClip: Int, of: Int): Boolean {
    if (!navigationBars("Clips").waitForExistence(15.0)) return false
    val tile = clipTile(atClip)
    if (!tile.waitForExistence(15.0)) return false
    tile.tap()
    return navigationBars("$atClip of $of").waitForExistence(15.0)
}
