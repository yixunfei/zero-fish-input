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
        // Scan complete rows in place. Only a split row moves to the next block.
        val rows = ByteArray(MAX_ROW)
        var retained = 0
        val output = destination.buffered(65536)
        while (true) {
            val read = input.read(rows, retained, rows.size - retained)
            if (read < 0) break
            require(read > 0)
            val limit = retained + read
            var start = 0
            for (i in retained until limit) {
                if (rows[i] != 10.toByte()) continue
                if (rows[start] == 0.toByte()) output.write(rows, start + 1, i - start)
                else expandRow(rows, start, i + 1, offsets, readings, output)
                start = i + 1
            }
            retained = limit - start
            require(retained < MAX_ROW)
            if (start > 0 && retained > 0) rows.copyInto(rows, 0, start, limit)
        }
        require(retained == 0)
        output.flush()
    }

    private fun expandRow(
        row: ByteArray, start: Int, limit: Int, offsets: IntArray, readings: ByteArray, output: OutputStream,
    ) {
        var end = start
        while (end < limit && row[end] != 9.toByte()) end++
        require(end < limit && end > start && (end - start) % 3 == 0)
        output.write(row, start, end - start + 1)
        for (i in start until end step 3) {
            val first = row[i].toInt() and 255
            val second = row[i + 1].toInt() and 255
            val third = row[i + 2].toInt() and 255
            require(first in 224..239 && second in 128..191 && third in 128..191)
            val code = ((first and 15) shl 12) or ((second and 63) shl 6) or (third and 63)
            val offset = offsets[code]
            require(offset >= 0)
            if (i > start) output.write(32)
            output.write(readings, offset + 1, readings[offset].toInt())
        }
        output.write(row, end, limit - end)
    }
}
