package dev.zeroinput.ime.localmodel

import java.io.File
import java.io.RandomAccessFile

/** Checks the reviewed GGUF header and split identity before publishing an installation. */
internal object GgufMetadata {
    fun verify(files: List<File>, expectedArchitecture: String, checkActive: () -> Unit = {}) {
        val headers = files.map { file ->
            checkActive()
            RandomAccessFile(file, "r").use { Reader(it, checkActive).readHeader() }
        }
        val first = headers.first()
        require(first.architecture == expectedArchitecture && first.fileType == 15L)
        if (headers.size == 1) {
            require(first.splitCount == null || first.splitCount == 0L)
        } else {
            val totalTensors = headers.sumOf { it.tensors }
            require(headers.withIndex().all { (index, header) ->
                header.splitNumber == index.toLong() && header.splitCount == headers.size.toLong() &&
                    header.splitTensors == totalTensors &&
                    (header.architecture == null || header.architecture == expectedArchitecture) &&
                    (header.fileType == null || header.fileType == 15L)
            })
        }
    }

    private data class Header(val tensors: Long, val architecture: String?, val fileType: Long?,
        val splitNumber: Long?, val splitCount: Long?, val splitTensors: Long?)

    private class Reader(private val file: RandomAccessFile, private val checkActive: () -> Unit) {
        private val limit = minOf(file.length(), 16L * 1024 * 1024)

        fun readHeader(): Header {
            require(file.readInt() == 0x47475546 && int() == 3)
            val tensors = long().also { require(it in 1..100_000) }
            val count = long().also { require(it in 1..1024) }.toInt()
            val keys = HashSet<String>()
            var architecture: String? = null
            val numbers = HashMap<String, Long>()
            repeat(count) {
                checkActive()
                val key = string(256)
                require(keys.add(key))
                val type = int()
                when (key) {
                    "general.architecture" -> { require(type == 8); architecture = string(64) }
                    "general.file_type" -> { require(type == 4); numbers[key] = int().toLong() }
                    "split.no", "split.count" -> {
                        require(type == 2)
                        numbers[key] = java.lang.Short.reverseBytes(file.readShort()).toLong() and 65535
                    }
                    "split.tensors.count" -> { require(type == 5); numbers[key] = int().toLong() }
                    else -> skipValue(type)
                }
            }
            require(file.filePointer <= limit)
            return Header(tensors, architecture, numbers["general.file_type"], numbers["split.no"],
                numbers["split.count"], numbers["split.tensors.count"])
        }

        private fun skipValue(type: Int) {
            when (type) {
                8 -> skip(long())
                9 -> {
                    val element = int()
                    val count = long().also { require(it in 0..500_000) }
                    if (element == 8) {
                        repeat(count.toInt()) { index ->
                            if (index % 64 == 0) checkActive()
                            skip(long())
                        }
                    } else skip(width(element) * count)
                }
                else -> skip(width(type))
            }
        }

        private fun width(type: Int): Long = when (type) {
            0, 1, 7 -> 1
            2, 3 -> 2
            4, 5, 6 -> 4
            10, 11, 12 -> 8
            else -> throw IllegalArgumentException("Unsupported GGUF metadata type")
        }

        private fun int(): Int = Integer.reverseBytes(file.readInt())
        private fun long(): Long = java.lang.Long.reverseBytes(file.readLong())

        private fun string(maximum: Int): String {
            val size = long()
            require(size in 1..maximum.toLong() && size <= limit - file.filePointer)
            return ByteArray(size.toInt()).also(file::readFully).toString(Charsets.UTF_8)
        }

        private fun skip(bytes: Long) {
            val position = file.filePointer
            require(bytes in 0..limit - position)
            file.seek(position + bytes)
        }
    }
}
