package com.hoiekim.turnip.app

/**
 * Test tags that the debug harnesses draw and the UI tests look up. Both sides read them from here, so renaming one on
 * either side alone fails to build instead of leaving a test that silently stops finding its element.
 */
object HarnessIdentifier {
    /** The sample movie's encode failure, drawn over a harness so a UI test can report it. */
    const val sampleMovieFailure = "harness-sample-movie-failure"

    /** Drawn by the Processing idle harness once anything calls its `popToRoot`, which in the app closes the cover to Home. */
    const val poppedToRoot = "harness-popped-to-root"
}
