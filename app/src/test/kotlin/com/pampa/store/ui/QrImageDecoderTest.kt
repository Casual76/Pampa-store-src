package com.pampa.store.ui

import android.graphics.ImageFormat
import android.graphics.Rect
import android.media.Image
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.impl.TagBundle
import androidx.camera.core.impl.utils.ExifData
import dev.antigravity.fluidengine.qr.FluidZxingQr
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QrImageDecoderTest {
    @Test
    fun zxingReadsFluidQrMatrixWithQuietZoneAtAllCameraRotations() {
        val qr = """{"v":1,"transferId":"test"}"""
        val matrix = checkNotNull(FluidZxingQr.encode(qr))
        val size = (matrix.size + 8) * 4
        val width = size + 8
        val y = ByteArray(width * size) { 0xff.toByte() }
        for (row in 0 until matrix.size * 4) {
            for (col in 0 until matrix.size * 4) {
                if (matrix[col / 4, row / 4]) y[(row + 16) * width + col + 20] = 0
            }
        }
        for (rotation in listOf(0, 90, 180, 270)) assertEquals(qr, QrImageDecoder.decode(y, width, size, rotation))
        assertNull(QrImageDecoder.decode(y, width + 1, size))
    }

    @Test
    fun imageProxyDecoderHonorsCropRowStrideAndPixelStride() {
        val qr = """{"v":1,"transferId":"stride-test"}"""
        val matrix = checkNotNull(FluidZxingQr.encode(qr))
        val cropSize = (matrix.size + 8) * 4
        val leftPad = 6
        val topPad = 4
        val fullWidth = cropSize + leftPad + 10
        val fullHeight = cropSize + topPad + 6
        val pixelStride = 2
        val rowStride = fullWidth * pixelStride + 12
        val raw = ByteArray(rowStride * fullHeight) { 0xff.toByte() }
        for (row in 0 until matrix.size * 4) {
            for (col in 0 until matrix.size * 4) {
                if (matrix[col / 4, row / 4]) {
                    val dstRow = topPad + row + 16
                    val dstCol = leftPad + col + 16
                    raw[dstRow * rowStride + dstCol * pixelStride] = 0
                }
            }
        }
        val proxy = FakeImageProxy(
            frameWidth = fullWidth,
            frameHeight = fullHeight,
            crop = Rect(leftPad, topPad, leftPad + cropSize, topPad + cropSize),
            rotation = 90,
            rawBuffer = ByteBuffer.wrap(raw),
            strideRow = rowStride,
            stridePixel = pixelStride,
        )
        assertEquals(qr, QrImageDecoder.decode(proxy))
    }

    private class FakeImageProxy(
        private val frameWidth: Int,
        private val frameHeight: Int,
        private var crop: Rect,
        rotation: Int,
        private val rawBuffer: ByteBuffer,
        private val strideRow: Int,
        private val stridePixel: Int,
    ) : ImageProxy {
        private val plane = object : ImageProxy.PlaneProxy {
            override fun getRowStride(): Int = strideRow
            override fun getPixelStride(): Int = stridePixel
            override fun getBuffer(): ByteBuffer = rawBuffer
        }
        private val info = object : ImageInfo {
            override fun getTagBundle(): TagBundle = TagBundle.emptyBundle()
            override fun getTimestamp(): Long = 0L
            override fun getRotationDegrees(): Int = rotation
            override fun populateExifData(exifBuilder: ExifData.Builder) = Unit
        }
        override fun close() = Unit
        override fun getCropRect(): Rect = crop
        override fun setCropRect(rect: Rect?) { if (rect != null) crop = rect }
        override fun getFormat(): Int = ImageFormat.YUV_420_888
        override fun getHeight(): Int = frameHeight
        override fun getWidth(): Int = frameWidth
        override fun getPlanes(): Array<ImageProxy.PlaneProxy> = arrayOf(plane)
        override fun getImageInfo(): ImageInfo = info
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getImage(): Image? = null
    }
}
