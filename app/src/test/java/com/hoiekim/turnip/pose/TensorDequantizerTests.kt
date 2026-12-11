package com.hoiekim.turnip.pose

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TensorDequantizerTests {
    @Test
    fun testUInt8BranchAppliesZeroPointThenScale() {
        val values = TensorDequantizer.floatsFromUInt8(
            data = byteArrayOf(0, 64, 128.toByte(), 255.toByte()),
            scale = 0.5f,
            zeroPoint = 128,
        )

        assertEquals(listOf(-64f, -32f, 0f, 63.5f), values)
    }

    @Test
    fun testUInt8BranchEmitsOneFloatPerByte() {
        val data = ByteArray(51) { 7 }

        assertEquals(51, TensorDequantizer.floatsFromUInt8(data = data, scale = 1f, zeroPoint = 0).size)
    }

    @Test
    fun testFloat32BranchReinterpretsBytesInOrder() {
        val source = listOf(1.5f, -2.25f, 0f, 3f, 0.001f, -0.001f, 100f, -100f)
        val data = bytes(source)

        val values = TensorDequantizer.floatsFromFloat32(data = data)

        assertEquals(source.size, values.size)
        for ((value, expected) in values.zip(source)) {
            assertEquals(expected, value, 0.0000001f)
        }
    }

    @Test
    fun testFloat32BranchDropsATrailingPartialFloat() {
        val source = listOf(1.5f, -2.25f, 0f, 3f, 0.001f, -0.001f, 100f, -100f)
        val data = bytes(source) + byteArrayOf(0x7f)

        assertEquals(source.size, TensorDequantizer.floatsFromFloat32(data = data).size)
    }

    /** [floats]' bytes as they sit in memory — native order, as `withUnsafeBytes` hands them over on iOS. */
    private fun bytes(floats: List<Float>): ByteArray {
        val buffer = ByteBuffer.allocate(floats.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        floats.forEach { buffer.putFloat(it) }
        return buffer.array()
    }
}
