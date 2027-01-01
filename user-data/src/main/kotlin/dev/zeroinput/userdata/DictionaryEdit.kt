package dev.zeroinput.userdata

data class DictionaryWord(val text: String, val reading: String, val weight: Int) {
    init {
        require(isValidText(text)) { "Invalid dictionary text" }
        require(reading.isEmpty() || isValidReading(reading)) { "Invalid dictionary reading" }
        require(weight >= 0) { "Invalid dictionary weight" }
    }

    companion object {
        fun isValidText(text: String): Boolean = DictionaryEditLimits.validText(text, 256)

        /** Public originals can omit a reading. Manual edits need explicit syllables. */
        fun isValidReading(reading: String): Boolean = reading.length in 1..1024 && reading.split(' ').all { part ->
            part.length in 1..12 && part.all { it in 'a'..'z' }
        }
    }
}

data class DictionaryEdit(val dictionaryId: String, val original: DictionaryWord?, val replacement: DictionaryWord?) {
    init {
        DictionaryEditLimits.id(dictionaryId)
        require(original != null || replacement != null)
    }
    val key: String get() = (original ?: requireNotNull(replacement)).let { "${it.text}\t${it.reading}" }
}

data class DictionaryEdits(val names: Map<String, String> = emptyMap(), val entries: List<DictionaryEdit> = emptyList()) {
    companion object {
        const val MAX_ENTRIES = 20_000
        const val MAX_NAME_LENGTH = 160
        fun isValidName(name: String): Boolean = DictionaryEditLimits.validText(name, MAX_NAME_LENGTH)
    }
}

internal object DictionaryEditLimits {
    const val ENTRIES = DictionaryEdits.MAX_ENTRIES
    const val BYTES = 5 * 1024 * 1024
    fun id(value: String) { require(value.matches(Regex("[a-z0-9_]{1,64}"))) { "Invalid dictionary identity" } }
    fun text(value: String, limit: Int) {
        require(validText(value, limit)) { "Invalid dictionary text" }
    }
    fun validText(value: String, limit: Int): Boolean {
        if (value.length > limit || value.isBlank() || value.any {
            it.isISOControl() || it == '\uFFFD' || Character.getType(it) == Character.FORMAT.toInt()
        }) return false
        var index = 0
        while (index < value.length) {
            val character = value[index++]
            if (character.isHighSurrogate()) {
                if (index == value.length || !value[index++].isLowSurrogate()) return false
            } else if (character.isLowSurrogate()) return false
        }
        return true
    }
}
