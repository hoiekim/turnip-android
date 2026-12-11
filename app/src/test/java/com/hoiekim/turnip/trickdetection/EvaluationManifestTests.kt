package com.hoiekim.turnip.trickdetection

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

/**
 * The detection evaluation's `labels.json`. Its Swift home is `TrickDetectionEvaluationTests.swift`, a device test
 * another part ports; it is declared here, beside the one JVM test that reads it, so that test compiles on its own.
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

class EvaluationManifestTests {
    /**
     * The shape every `labels.json` has today: bare `[start, end]` pairs, keys the evaluation doesn't read, and a video
     * nobody has labelled.
     */
    @Test
    fun testDecodesTricksAsStartEndPairs() {
        val manifest = decode(
            """
            {
              "about": "Hand-labelled trick windows.",
              "clips": [
                { "video": "a.MOV", "group": "tripod", "tricks": [[7.3, 10.5], [14.5, 17.0]], "notes": "Near." },
                { "video": "b.MOV", "group": "unlabelled", "tricks": null, "notes": "Not labelled." }
              ]
            }
            """.trimIndent(),
        )

        assertEquals(listOf("a.MOV", "b.MOV"), manifest.clips.map { it.video })
        assertEquals(
            listOf(LabelledTrick(window = 7.3..10.5), LabelledTrick(window = 14.5..17.0)),
            manifest.clips[0].tricks,
        )
        assertNull(manifest.clips[1].tricks)
    }

    @Test
    fun testDecodesATrickThatSaysWhoDidIt() {
        val tricks = decodeTricks(
            """
            [{ "window": [12.0, 13.6], "person": "teal shirt", "at": [0.25, 0.6] }]
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                LabelledTrick(
                    window = 12.0..13.6,
                    person = "teal shirt",
                    position = LabelledTrick.Position(x = 0.25f, y = 0.6f),
                ),
            ),
            tricks,
        )
    }

    /**
     * A take can be labelled a trick at a time: pairs and objects in one list, and an object that names the person
     * before anyone has placed them.
     */
    @Test
    fun testDecodesPairsAndObjectsTogether() {
        val tricks = decodeTricks(
            """
            [[1, 2], { "window": [3, 4] }, { "window": [5, 6], "person": "grey hoodie" }]
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                LabelledTrick(window = 1.0..2.0),
                LabelledTrick(window = 3.0..4.0),
                LabelledTrick(window = 5.0..6.0, person = "grey hoodie"),
            ),
            tricks,
        )
    }

    @Test
    fun testRejectsAWindowThatIsNotStartBeforeEnd() {
        val cases = listOf(
            "[[7.3]]",
            "[[7.3, 10.5, 12]]",
            "[[10.5, 7.3]]",
            "[[7.3, 7.3]]",
            """[{ "window": [10.5, 7.3] }]""",
        )
        for (case in cases) {
            assertThrows(case) { decodeTricks(case) }
        }
    }

    /**
     * `at` is a fraction of the frame, so pixel coordinates fail loudly rather than score every trick as the wrong
     * person.
     */
    @Test
    fun testRejectsAPositionThatIsNotAFractionOfTheFrame() {
        val cases = listOf("""[{ "window": [1, 2], "at": [540, 960] }]""", """[{ "window": [1, 2], "at": [0.5] }]""")
        for (case in cases) {
            assertThrows(case) { decodeTricks(case) }
        }
    }

    /** iOS's `JSONDecoder()` with its defaults: keys the type doesn't declare are skipped, not rejected. */
    private val json = Json { ignoreUnknownKeys = true }

    private fun decode(text: String): EvaluationManifest = json.decodeFromString(EvaluationManifest.serializer(), text)

    private fun decodeTricks(text: String): List<LabelledTrick> =
        json.decodeFromString(ListSerializer(LabelledTrick.serializer()), text)

    private fun assertThrows(message: String, block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            return
        }
        fail("expected an error: $message")
    }
}
