package dev.zeroinput.engine.rime

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream

/** Restores original public YAML rows from an APK-only reading map. */
internal object ReadingMapDecoder {
    private const val MAX_ROW = 8192

    fun copy(source: InputStream, destination: OutputStream) {
        val input = DataInputStream(source.buffered(65536))
        val count = input.readUnsignedShort()
        val offsets = IntArray(65536) { -1 }
        val readings = ByteArray(count * 32)
        repeat(count) { index ->
            val code = input.readUnsignedShort()
            val size = input.readUnsignedByte()
            require(code >= 0x800 && code !in 0xd800..0xdfff && offsets[code] == -1 && size in 1..31)
            offsets[code] = index * 32
            readings[index * 32] = size.toByte()
            input.readFully(readings, index * 32 + 1, size)
        }
        val row = ByteArray(MAX_ROW)
        var length = 0
        val output = destination.buffered(65536)
        while (true) {
            val next = input.read()
            if (next < 0) break
            require(length < row.size)
            row[length++] = next.toByte()
            if (next == 10) {
                if (row[0] == 0.toByte()) output.write(row, 1, length - 1)
                else expandRow(row, length, offsets, readings, output)
                length = 0
            }
        }
        require(length == 0)
        output.flush()
    }

    private fun expandRow(row: ByteArray, length: Int, offsets: IntArray, readings: ByteArray, output: OutputStream) {
        var end = 0
        while (end < length && row[end] != 9.toByte()) end++
        require(end in 3 until length && end % 3 == 0)
        output.write(row, 0, end + 1)
        for (i in 0 until end step 3) {
            val first = row[i].toInt() and 255
            val second = row[i + 1].toInt() and 255
            val third = row[i + 2].toInt() and 255
            require(first in 224..239 && second in 128..191 && third in 128..191)
            val code = ((first and 15) shl 12) or ((second and 63) shl 6) or (third and 63)
            val offset = offsets[code]
            require(offset >= 0)
            if (i > 0) output.write(32)
            output.write(readings, offset + 1, readings[offset].toInt())
        }
        output.write(row, end, length - end)
    }
}
