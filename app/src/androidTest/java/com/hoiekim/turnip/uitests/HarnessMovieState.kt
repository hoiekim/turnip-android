package com.hoiekim.turnip.uitests

import com.hoiekim.turnip.app.HarnessIdentifier

/**
 * Why a harness editor hasn't loaded its movie, for a test's failure message: the harness's own account of a failed
 * encode when it drew one, otherwise whether the editor couldn't read the movie it was given or was still loading.
 * The app's log, which has the rest, isn't in the test output.
 */
val HarnessApp.harnessMovieState: String
    get() {
        val note = staticTexts(HarnessIdentifier.sampleMovieFailure)
        if (note.exists) return note.label
        val loadFailure = element(hasLabelPrefix("Couldn't load this clip"))
        return if (loadFailure.exists) {
            "the movie encoded, but the editor couldn't read it"
        } else {
            "the editor was still loading"
        }
    }
