package dev.zeroinput.ime.core.stego

import java.security.MessageDigest
import java.util.Base64

class MappingCapacityFailure : StegoFormatFailure()
class MappingUnavailable : StegoFormatFailure()

/** Four ordered, prefix-free tokens encode successive two-bit groups of an authenticated envelope. */
class LanguageMapping(symbols: List<String>) {
    val tokens: List<String> = java.util.Collections.unmodifiableList(ArrayList(symbols))

    init {
        require(tokens.size == 4 && tokens.all { token ->
            token.length in 1..12 && token.isNotBlank() && token.none { it.isWhitespace() || it.isISOControl() } &&
                Charsets.UTF_8.newEncoder().canEncode(token)
        })
        require(tokens.indices.all { i -> tokens.indices.none { j -> i != j && tokens[i].startsWith(tokens[j]) } })
    }

    private val id = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(tokens.joinToString("\u0000").toByteArray(Charsets.UTF_8))
    )

    /** Public associated-data context for a mapped message without a user cover. */
    val binding = "ZeroInput mapped message $id"

    fun encode(cover: String, envelope: ByteArray): String {
        if (cover.isNotEmpty()) StegoCarrierCodec.checkCover(cover)
        if (envelope.size !in 1..StegoCarrierCodec.MAX_ENVELOPE) throw StegoFormatFailure()
        return buildString {
            append(START).append(id).append(':').append(cover.length).append(']').append(cover)
            for (byte in envelope) {
                for (shift in 6 downTo 0 step 2) append(tokens[(byte.toInt() ushr shift) and 3])
                if (length > StegoCarrierCodec.MAX_UNITS) throw MappingCapacityFailure()
            }
        }.also { if (StegoCarrierCodec.utf8Length(it) > StegoCarrierCodec.MAX_BYTES) throw MappingCapacityFailure() }
    }

    private fun bytes(value: String, start: Int): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        var offset = start
        var groups = 0
        var accumulator = 0
        while (offset < value.length) {
            val digit = tokens.indexOfFirst { value.startsWith(it, offset) }
            if (digit < 0) throw StegoFormatFailure()
            offset += tokens[digit].length
            accumulator = (accumulator shl 2) or digit
            if (++groups == 4) {
                if (bytes.size() == StegoCarrierCodec.MAX_ENVELOPE) throw StegoFormatFailure()
                bytes.write(accumulator)
                groups = 0
                accumulator = 0
            }
        }
        if (groups != 0 || bytes.size() == 0) throw StegoFormatFailure()
        return bytes.toByteArray()
    }

    companion object {
        const val START = "[ZIM1:"

        /** Convert a mapped carrier to the existing exact-cover format for inspection and authenticated opening. */
        fun standard(value: String, dictionaries: List<LanguageMapping>): String {
            if (!value.startsWith(START)) return value
            StegoCarrierCodec.checkText(value)
            val idEnd = value.indexOf(':', START.length)
            if (idEnd != START.length + 43) throw StegoFormatFailure()
            val id = value.substring(START.length, idEnd)
            val dictionary = dictionaries.firstOrNull { it.id == id } ?: throw MappingUnavailable()
            val end = value.indexOf(']', idEnd + 1)
            if (end - idEnd !in 2..4) throw StegoFormatFailure()
            val lengthText = value.substring(idEnd + 1, end)
            val length = lengthText.toIntOrNull() ?: throw StegoFormatFailure()
            if (length !in 0..512 || length.toString() != lengthText || end + 1 + length >= value.length) throw StegoFormatFailure()
            val cover = if (length == 0) dictionary.binding else value.substring(end + 1, end + 1 + length)
            val bytes = dictionary.bytes(value, end + 1 + length)
            return try { StegoCarrierCodec.encode(cover, bytes, StegoTransport.VISIBLE_BASE64) }
            finally { bytes.fill(0) }
        }
    }
}
