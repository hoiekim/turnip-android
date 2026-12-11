package com.hoiekim.turnip.contribution

import com.hoiekim.turnip.foundation.TimeInterval
import com.hoiekim.turnip.pose.PoseFrameResult
import kotlinx.serialization.Serializable


// Stubs for the profile part (docs/PORTING.md §7): deleted at merge, replaced by the real port.

@Serializable
enum class LabelOrigin(val rawValue: String) {
    typed("typed"),
    vocabulary("vocabulary"),
    model("model"),
}

@Serializable
data class ClipName(val name: String, val origin: LabelOrigin)

data class TrickVocabulary(val taxonomyVersion: Int, val entries: List<Entry>) {
    data class Entry(val canonical: String, val aliases: List<String>)

    /** `canonicalName(for:)`. */
    fun canonicalName(name: String): String? = TODO("stub")

    companion object {
        val seed: TrickVocabulary get() = TODO("stub")

        fun normalized(name: String): String = TODO("stub")
    }
}

class VocabularyStore {
    val current: TrickVocabulary get() = TODO("stub")

    companion object {
        val shared: VocabularyStore get() = TODO("stub")
    }
}

data class ContributionPose(val sampleRate: Float, val slots: List<List<Float>?>) {
    val canonicalFrameCount: Int get() = TODO("stub")
    val tkp1: ByteArray get() = TODO("stub")

    val gzippedTKP1: ByteArray? get() = TODO("stub")

    companion object {
        val canonicalRate: Float = 10f
        val keypointCount: Int = 17
        /** `init?(frames:duration:)`. */
        fun frames(frames: List<PoseFrameResult>, duration: TimeInterval): ContributionPose? = TODO("stub")

        /** `init?(tkp1:)`. */
        fun tkp1(tkp1: ByteArray): ContributionPose? = TODO("stub")

        /** `init?(gzippedTKP1:)`. */
        fun gzippedTKP1(gzippedTKP1: ByteArray): ContributionPose? = TODO("stub")
    }
}

interface SecretStore {
    /** `value(for:)`. */
    fun value(name: String): String?

    /** `setValue(_:for:)`. */
    fun setValue(value: String, name: String)
}

class KeychainSecretStore(val service: String = "com.hoiekim.turnip.farm") : SecretStore {
    override fun value(name: String): String? = TODO("stub")

    override fun setValue(value: String, name: String): Unit = TODO("stub")
}
