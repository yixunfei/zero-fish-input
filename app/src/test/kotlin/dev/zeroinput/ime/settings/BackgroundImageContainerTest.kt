package dev.zeroinput.ime.settings

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import org.junit.Assert.assertThrows
import org.junit.Test

class BackgroundImageContainerTest {
    @Test fun unreadBytesInTheBufferCannotCompleteAnImage() {
        for (image in listOf(png(), jpeg())) {
            BackgroundImageContainer.requireComplete(image, image.size)
            for (size in image.indices) {
                assertThrows(IllegalArgumentException::class.java) {
                    BackgroundImageContainer.requireComplete(image, size)
                }
            }
        }
    }

    @Test fun pngRejectsBrokenChecksumsAndLengthsThatWouldOverflow() {
        val corrupted = png()
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 1).toByte()
        reject(corrupted)
        for (length in listOf(-1, Int.MAX_VALUE)) {
            reject(ByteBuffer.wrap(png()).putInt(8, length).array())
        }
    }

    @Test fun jpegSkipsEmbeddedEndMarkersAndHandlesRestartAndAdditionalScans() {
        val jpeg = jpeg()
        val withThumbnail = jpeg.copyOf(2) + bytes(0xff, 0xe1, 0, 4, 0xff, 0xd9) + jpeg.copyOfRange(2, jpeg.size)
        BackgroundImageContainer.requireComplete(withThumbnail, withThumbnail.size)
        reject(withThumbnail.copyOf(withThumbnail.size - 2))
        val scans = jpeg.copyOf(jpeg.size - 2) + bytes(0xff, 0, 0xd9, 0xff, 0xd0, 0xff, 0xda, 0, 2, 1)
        reject(scans)
        val complete = scans + bytes(0xff, 0xff, 0xd9)
        BackgroundImageContainer.requireComplete(complete, complete.size)
    }

    @Test fun webpCountsPaddingAndKeepsChunksInsideTheDeclaredContainer() {
        val riff = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(14).put("WEBPVP8L".toByteArray()).putInt(1).put(1).put(0)
        BackgroundImageContainer.requireComplete(riff.array(), 22)
        reject(riff.array().copyOf(21))
        reject(riff.putInt(4, 13).array())
        riff.putInt(4, 14)
        for (length in listOf(-1, Int.MAX_VALUE, 3)) reject(riff.putInt(16, length).array())
    }

    // Framing only. KeyboardBackgroundTest imports real Android-encoded rasters.
    private fun jpeg() = bytes(0xff, 0xd8, 0xff, 0xda, 0, 5, 1, 2, 3, 4, 5, 0xff, 0xd9)

    private fun png(): ByteArray {
        fun chunk(name: String, data: ByteArray): ByteArray {
            val body = name.toByteArray() + data
            val crc = CRC32().apply { update(body) }
            return ByteBuffer.allocate(body.size + 8).putInt(data.size).put(body).putInt(crc.value.toInt()).array()
        }
        return bytes(137, 80, 78, 71, 13, 10, 26, 10) +
            chunk("IHDR", ByteArray(13)) + chunk("IDAT", bytes(1)) + chunk("IEND", ByteArray(0))
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun reject(bytes: ByteArray) {
        assertThrows(IllegalArgumentException::class.java) {
            BackgroundImageContainer.requireComplete(bytes, bytes.size)
        }
    }
}
