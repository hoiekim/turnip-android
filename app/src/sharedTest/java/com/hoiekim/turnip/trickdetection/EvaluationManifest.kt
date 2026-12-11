package com.hoiekim.turnip.trickdetection

import kotlinx.serialization.Serializable

/**
 * The detection evaluation's `labels.json`: one entry per video in the evaluation directory. Its Swift home is
 * `TrickDetectionEvaluationTests.swift`; it lives in the shared test sources so the device evaluation and the JVM
 * `EvaluationManifestTests` read the same declaration.
 */
@Serializable
data class EvaluationManifest(
    val clips: List<Clip>,
) {
    @Serializable
    data class Clip(
        /** File name, relative to the evaluation directory. */
        val video: String,
        /**
         * Totals are reported per group, so footage the detector is not built for (handheld, several people) does not
         * blur the number for footage it is.
         */
        val group: String,
        /**
         * Labelled tricks, each `[start, end]` seconds or an object that also says who did it ([LabelledTrick]); null
         * for a video nobody has labelled, which reports its clips without a score.
         */
        val tricks: List<LabelledTrick>? = null,
    )
}
