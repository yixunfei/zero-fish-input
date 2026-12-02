package dev.zeroinput.ime.ui

import java.io.InputStream
import java.security.MessageDigest

/** Bounded parser for the checked-in public catalog; never accepts user files. */
internal object RgiEmojiData {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_ROW_CHARS = 4096
    private val imageKey = Regex("[0-9a-f]{4,6}(?:_[0-9a-f]{4,6}){0,15}")
    private val publicCategories = setOf(EmojiCategory.SMILEYS, EmojiCategory.PEOPLE, EmojiCategory.NATURE,
        EmojiCategory.FOOD, EmojiCategory.TRAVEL, EmojiCategory.ACTIVITY, EmojiCategory.OBJECTS,
        EmojiCategory.SYMBOLS, EmojiCategory.FLAGS)

    fun read(input: InputStream): List<EmojiEntry> {
        val digest = MessageDigest.getInstance("SHA-256")
        val entries = input.use { parse(rows(it, digest)) }
        val checksum = digest.digest().joinToString("") { "%02x".format(it) }
        require(checksum == RgiEmojiVersion.SHA256) { "Invalid bundled emoji checksum" }
        return entries
    }

    private fun rows(input: InputStream, digest: MessageDigest): Sequence<String> = sequence {
        val buffer = ByteArray(8192)
        val row = ByteArray(MAX_ROW_CHARS * 4)
        var length = 0
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_BYTES) { "Invalid bundled emoji data" }
            digest.update(buffer, 0, count)
            for (i in 0 until count) {
                val byte = buffer[i]
                if (byte == '\n'.code.toByte()) {
                    yield(String(row, 0, length, Charsets.UTF_8).removeSuffix("\r"))
                    length = 0
                } else {
                    require(length < row.size) { "Invalid bundled emoji row" }
                    row[length++] = byte
                }
            }
        }
        if (length > 0) yield(String(row, 0, length, Charsets.UTF_8))
    }

    internal fun parse(text: String): List<EmojiEntry> {
        require(text.length <= MAX_BYTES) { "Invalid bundled emoji data" }
        return parse(text.lineSequence())
    }

    private fun parse(lines: Sequence<String>): List<EmojiEntry> {
        val entries = ArrayList<EmojiEntry>(RgiEmojiVersion.COUNT)
        lines.filter { it.isNotBlank() && !it.startsWith('#') }.forEach { line ->
            require(line.length <= MAX_ROW_CHARS && entries.size < RgiEmojiVersion.COUNT) { "Invalid bundled emoji row" }
            val parts = line.split('\t')
            require(parts.size == 8 && parts[2].isNotBlank() && parts[3].isNotBlank()) { "Invalid bundled emoji row" }
            val value = decode(parts[0])
            val category = EmojiCategory.valueOf(parts[1])
            require(category in publicCategories && imageKey.matches(parts[5])) { "Invalid bundled emoji category" }
            require(parts[6].length <= 128 && (parts[7] == "fully-qualified" || parts[7] == "component")) { "Invalid bundled emoji status" }
            entries += EmojiEntry(value, category, parts[4], name = parts[3], englishName = parts[2],
                artworkKey = parts[5], variantKey = parts[6], isComponent = parts[7] == "component")
        }
        require(entries.size == RgiEmojiVersion.COUNT && entries.map { it.value }.distinct().size == entries.size) {
            "Incomplete bundled emoji catalog"
        }
        return entries
    }

    private fun decode(sequence: String): String {
        val parts = sequence.split(' ')
        require(parts.size in 1..16) { "Invalid bundled emoji sequence" }
        return buildString {
            parts.forEach {
                val value = it.toInt(16)
                require(Character.isValidCodePoint(value) && value !in 0xD800..0xDFFF) { "Invalid bundled emoji code point" }
                appendCodePoint(value)
            }
        }
    }
}
