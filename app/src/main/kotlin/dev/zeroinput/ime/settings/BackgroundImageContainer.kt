package dev.zeroinput.ime.settings

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** BitmapFactory can return partial pixels at EOF. Check framing before accepting a replacement. */
internal object BackgroundImageContainer {
    fun requireComplete(bytes: ByteArray, size: Int) {
        require(size in 12..bytes.size)
        val input = ByteBuffer.wrap(bytes, 0, size)
        when {
            input.getLong(0) == 0x89504E470D0A1A0AuL.toLong() -> checkPng(input)
            input.getShort(0) == 0xffd8.toShort() -> checkJpeg(input)
            input.getInt(0) == 0x52494646 && input.getInt(8) == 0x57454250 -> checkWebp(input)
            else -> throw IllegalArgumentException()
        }
    }

    private fun checkPng(input: ByteBuffer) {
        input.position(8)
        val crc = CRC32()
        var hasData = false
        while (input.remaining() >= 12) {
            val length = input.int
            require(length in 0..input.remaining() - 8)
            crc.reset()
            crc.update(input.array(), input.position(), length + 4)
            val type = input.int
            input.position(input.position() + length)
            require(input.int == crc.value.toInt())
            when (type) {
                0x49444154 -> hasData = true // IDAT
                0x49454e44 -> { // IEND
                    require(hasData && length == 0)
                    return
                }
            }
        }
        throw IllegalArgumentException()
    }

    private fun checkJpeg(input: ByteBuffer) {
        input.position(2)
        var sawScan = false
        var inScan = false
        while (input.hasRemaining()) {
            if (input.get() != 0xff.toByte()) {
                require(inScan)
                continue
            }
            var marker: Int
            do {
                require(input.hasRemaining())
                marker = input.get().toInt() and 0xff
            } while (marker == 0xff)
            when (marker) {
                0x00, in 0xd0..0xd7 -> require(inScan) // Stuffed byte or restart marker.
                0x01 -> continue // Standalone TEM marker.
                0xd9 -> {
                    require(sawScan)
                    return
                }
                else -> {
                    // Skip entire segments, including thumbnails that contain their own end marker.
                    require(marker != 0xd8 && input.remaining() >= 2)
                    val length = input.short.toInt() and 0xffff
                    require(length >= 2 && length - 2 <= input.remaining())
                    input.position(input.position() + length - 2)
                    inScan = marker == 0xda
                    if (inScan) sawScan = true
                }
            }
        }
        throw IllegalArgumentException()
    }

    private fun checkWebp(input: ByteBuffer) {
        input.order(ByteOrder.LITTLE_ENDIAN)
        val length = input.getInt(4)
        require(length in 12..input.limit() - 8)
        input.limit(length + 8)
        input.position(12)
        while (input.hasRemaining()) {
            require(input.remaining() >= 8)
            input.position(input.position() + 4)
            val chunk = input.int
            require(chunk in 0..input.remaining())
            val padded = chunk + (chunk and 1)
            require(padded <= input.remaining())
            input.position(input.position() + padded)
        }
    }
}
