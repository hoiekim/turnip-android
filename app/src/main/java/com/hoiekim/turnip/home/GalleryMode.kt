package com.hoiekim.turnip.home

/**
 * Which workflow the Gallery tab is currently in: standard Turnip single-video clip creation, or Spinach
 * ("spin" + "patch") multi-video selection for stitching clips into a collage video.
 */
enum class GalleryMode {
    turnip,
    spinach,
    ;

    /** The opposite mode, used by the header toggle. */
    val toggled: GalleryMode
        get() = when (this) {
            turnip -> spinach
            spinach -> turnip
        }

    val displayName: String
        get() = when (this) {
            turnip -> "Turnip"
            spinach -> "Spinach"
        }
}
