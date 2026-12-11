package com.hoiekim.turnip.livepose

import com.hoiekim.turnip.pose.*
import java.io.File

// Stubs for the processing part (docs/PORTING.md §7): only the members it uses, mirroring
// Turnip/LivePose/PoseFrameStore.swift. Everything with logic is TODO("stub").

/**
 * Turnip/LivePose/PoseFrameStore.swift. `init(frames:)` and `init(copying url:)` differ by type, so they are
 * constructors taking the internal names `frames` and `url`.
 */
class PoseFrameStore() {
    constructor(frames: List<MultiPoseFrame>) : this() {
        TODO("stub")
    }

    constructor(url: File) : this() {
        TODO("stub")
    }

    val count: Int get() = TODO("stub")
    val isEmpty: Boolean get() = TODO("stub")

    fun append(frame: MultiPoseFrame): Unit = TODO("stub")

    fun flush(): Unit = TODO("stub")

    fun loadAll(): List<MultiPoseFrame> = TODO("stub")

    fun frames(): Sequence<MultiPoseFrame> = TODO("stub")

    fun copyFile(url: File): Unit = TODO("stub")

    fun discard(): Unit = TODO("stub")
}
