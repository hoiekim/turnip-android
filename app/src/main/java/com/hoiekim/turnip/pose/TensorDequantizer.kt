package com.hoiekim.turnip.pose

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns a model output tensor's raw bytes into floats.
 *
 * Takes the values rather than a LiteRT `Tensor` so it is testable without the interpreter and the bundled model:
 * `MoveNetMultiPoseModel` unpacks the tensor and calls in here. The two overloads are named after Swift's labels
 * (`floats(fromUInt8:)`, `floats(fromFloat32:)`).
 */
object TensorDequantizer {
    /** Undoes affine uint8 quantization: `value = (byte - zeroPoint) * scale`. */
    fun floatsFromUInt8(data: ByteArray, scale: Float, zeroPoint: Int): List<Float> =
        data.map { ((it.toInt() and 0xFF).toFloat() - zeroPoint.toFloat()) * scale }

    /**
     * Reinterprets the bytes as float32, in the device's byte order (the tensor's own memory). Trailing bytes that
     * do not complete a float are dropped rather than read past the end of the buffer.
     */
    fun floatsFromFloat32(data: ByteArray): List<Float> {
        val floatCount = data.size / Float.SIZE_BYTES
        val floats = ByteBuffer.wrap(data).order(ByteOrder.nativeOrder()).asFloatBuffer()
        return List(floatCount) { floats.get(it) }
    }
}
