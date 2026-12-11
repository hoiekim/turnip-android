package com.hoiekim.turnip.media

import androidx.media3.common.MediaItem

/**
 * An item that renders like the thumbnail and the gallery, not like an unmodified HDR decode: Swift's
 * `AVPlayerItem(sdrAsset:)`, here as a Media3 [MediaItem] factory beside the type it builds.
 *
 * Phone video is commonly HDR-graded (HLG or HDR10 capture is on by default on many phones), and played on a surface
 * that presents HDR it renders visibly brighter than the SDR still a retriever or the thumbnail loader produces. On
 * iOS the item opts out of its per-frame HDR display metadata; on Android the opt-out is the surface: present the
 * player on a `TextureView`, which composes in SDR and tone-maps HDR frames down (Android 13 and later), never on an
 * HDR-capable `SurfaceView`. Every player surface the app builds (`BareVideoPlayerView`) follows that rule, so this
 * factory is the one place a playback item is made.
 */
fun MediaItem(sdrAsset: AVAsset): MediaItem = MediaItem.fromUri(sdrAsset.url.toString())
