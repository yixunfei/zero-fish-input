package dev.zeroinput.engine.dictionary.importer

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction
import java.util.concurrent.CancellationException

/** Parses a bounded data dictionary, never Rime schemas, custom tags or executable configuration. */
class RimeTextDictionaryParser : PublicDictionaryParser {
    companion object { const val MAX_ENTRIES = 5_000_000 }

    override fun parse(input: InputStream, emit: (PublicDictionaryEntry) -> Unit) {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val reader = InputStreamReader(input, decoder).buffered()
        checkActive()
        reader.mark(1)
        if (reader.read() != '\uFEFF'.code) reader.reset()
        val header = StringBuilder()
        var started = false
        var ended = false
        while (true) {
            val line = boundedLine(reader) ?: break
            if (line.trim() == "---") started = true
            if (line.trim() == "...") { ended = true; break }
            if (started) header.appendLine(line)
            require(header.length <= 32_768) { "Dictionary header too large" }
        }
        require(started && ended) { "Missing dictionary header" }
        val options = LoaderOptions().apply {
            isAllowDuplicateKeys = false
            maxAliasesForCollections = 0
            nestingDepthLimit = 8
            codePointLimit = 32_768
        }
        val metadata = Yaml(SafeConstructor(options)).load<Any>(header.toString()) as? Map<*, *>
            ?: error("Invalid dictionary header")
        val columns = if ("columns" in metadata) {
            val declared = metadata["columns"]
            require(declared is List<*>)
            declared.map { require(it is String); it }
        } else listOf("text", "code", "weight")
        require(columns.size in 1..4 && columns.toSet().size == columns.size && "text" in columns)
        require(columns.all { it in setOf("text", "code", "weight", "stem") })
        var count = 0
        while (true) {
            val line = boundedLine(reader) ?: break
            if (line.isBlank() || line.startsWith('#')) continue
            require(++count <= MAX_ENTRIES) { "Dictionary entry limit" }
            checkActive()
            val fields = line.split('\t')
            require(fields.size <= columns.size)
            fun field(name: String) = columns.indexOf(name).takeIf { it >= 0 }?.let(fields::getOrNull).orEmpty()
            val weight = parseWeight(field("weight"))
            emit(PublicDictionaryEntry(field("text"), PublicPinyin.normalize(field("code")), weight))
        }
        require(count > 0) { "Empty dictionary" }
    }

    private fun parseWeight(raw: String): Long {
        if (raw.isEmpty()) return 1L
        // Normalized dictionaries contain millions of already integral weights.
        if (raw.length <= 10 && raw.all { it in '0'..'9' }) return raw.toLong().also { require(it <= Int.MAX_VALUE) }
        val text = raw.removeSuffix("%")
        require(text.length in 1..64) { "Invalid dictionary weight" }
        val number = text.toBigDecimalOrNull() ?: throw IllegalArgumentException("Invalid dictionary weight")
        require(number.scale() in -64..64 && number.signum() >= 0)
        // Validate before truncating. Binary rounding can conceal an out-of-range value.
        val scaled = if (raw.endsWith('%')) number.movePointRight(2) else number
        require(scaled <= Int.MAX_VALUE.toBigDecimal())
        return scaled.toLong()
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw CancellationException()
    }

    private fun boundedLine(reader: java.io.Reader): String? {
        checkActive()
        val line = StringBuilder()
        while (true) {
            val value = reader.read()
            if (value < 0) return line.toString().takeIf { it.isNotEmpty() }
            if (value == 10) return line.toString().removeSuffix("\r")
            require(line.length < 8192) { "Dictionary line too long" }
            line.append(value.toChar())
        }
    }
}
