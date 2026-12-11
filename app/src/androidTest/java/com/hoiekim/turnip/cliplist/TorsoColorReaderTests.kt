package com.hoiekim.turnip.cliplist

import android.graphics.Bitmap
import android.graphics.Color
import com.hoiekim.turnip.foundation.CGPoint
import com.hoiekim.turnip.pose.LabColor
import com.hoiekim.turnip.pose.PixelBuffer
import com.hoiekim.turnip.pose.copying
import com.hoiekim.turnip.pose.TorsoColorReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device half of `ClipFilterTests.swift`: reading a real bitmap's pixels. */
class TorsoColorReaderTests {
    /**
     * Keypoints are y down from the top of the frame; a reader that took rows bottom-up would read the legs for the
     * shirt.
     */
    @Test
    fun readsPixelsTopDownAsTheKeypointsAre() {
        // Rows are top-down in a bitmap: the top two red, the bottom two blue.
        val pixels = IntArray(16) { index -> if (index / 4 < 2) Color.RED else Color.BLUE }
        val image = Bitmap.createBitmap(pixels, 4, 4, Bitmap.Config.ARGB_8888)

        val colors = TorsoColorReader.colors(
            PixelBuffer.copying(image),
            listOf(CGPoint(0.5, 0.1), CGPoint(0.5, 0.9), CGPoint(1.2, 0.5)),
        )

        assertEquals("a point outside the frame is skipped", 2, colors.size)
        assertTrue(colors[0].distance(LabColor.red(red = 1f, green = 0f, blue = 0f)) < 1)
        assertTrue(colors[1].distance(LabColor.red(red = 0f, green = 0f, blue = 1f)) < 1)
    }
}
