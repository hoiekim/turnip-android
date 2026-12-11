package com.hoiekim.turnip.pose

import android.graphics.Bitmap
import com.hoiekim.turnip.foundation.CGRect

/**
 * Turns a source frame into a [PoseModelInput]: letterbox into an input sized to the frame's own aspect through
 * [PixelRenderer] (Core Image's role on iOS), then repack the rendered 32BGRA target as interleaved RGB.
 *
 * The input size is decided per frame (`FramePreprocessor(frameSize, longSide)`), from the frame's upright extent,
 * so a portrait and a landscape take each get an input their own shape without the caller choosing one.
 *
 * Synchronous and callable from any thread, which is what lets the live path run it inside the camera analyzer and
 * the file path run it from the sampler's handler, with a single preprocess implementation between them. The source
 * pixel format is not constrained: the renderer reads the camera's native Y′CbCr as readily as a BGRA frame, and the
 * 32BGRA contract in `FramePreprocessor.packRGB` is on the rendered target.
 */
data class PoseInputPreparer(
    /** The longer side of every input this prepares. */
    val longSide: Int,
) {
    /**
     * [rotationDegrees] uprights the source before letterboxing it — clockwise, in camera rotation terms. The file
     * path's frames are already upright (`VideoFrameSampler` turns them by the track's rotation first) and use the
     * default of 0; the live path's frames arrive in the sensor's own orientation and pass the rotation between the
     * analysis and recording streams, so MoveNet always scores an upright frame instead of a sideways one — it is
     * trained on upright subjects and degrades noticeably otherwise. Rotating before the letterbox rather than after
     * means only kept frames pay for it, and it makes `mapping.sourceExtent` already the recording's orientation, so
     * the returned keypoints need no separate rotation once they are frame-normalized.
     */
    fun prepare(pixelBuffer: PixelBuffer, rotationDegrees: Int = 0): PoseModelInput {
        val sourceExtent = CGRect(0.0, 0.0, pixelBuffer.width.toDouble(), pixelBuffer.height.toDouble())
        val (uprightTransform, uprightExtent) = FramePreprocessor.uprightTransform(sourceExtent, rotationDegrees)
        val preprocessor = FramePreprocessor(frameSize = uprightExtent.size, longSide = longSide)
        val (letterboxTransform, mapping) = preprocessor.letterboxGeometry(uprightExtent)
        val outputBuffer = preprocessor.makeTargetBuffer()
        PixelRenderer.render(pixelBuffer, uprightTransform.concatenating(letterboxTransform), outputBuffer)
        return PoseModelInput(tensor = preprocessor.packRGB(outputBuffer), mapping = mapping)
    }

    /**
     * [prepare] for a camera frame the live path holds as a [Bitmap] (CameraX's `ImageProxy.toBitmap()`, in the
     * sensor's orientation): copied into a [PixelBuffer], then the same path. An Android addition — on iOS the live
     * path hands over the capture's `CVPixelBuffer` itself.
     */
    fun prepare(bitmap: Bitmap, rotationDegrees: Int = 0): PoseModelInput =
        prepare(pixelBuffer = PixelBuffer.copying(bitmap), rotationDegrees = rotationDegrees)
}
