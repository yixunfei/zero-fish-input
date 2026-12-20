package dev.zeroinput.languagepack

internal data class PackDictionaryEntry(val shortcut: String, val value: String) {
    companion object {
        fun isShortcutSymbol(value: Char): Boolean =
            value in '0'..'9' || value == '\'' || value == '_' || value == '-'

        fun isShortcutCharacter(value: Char): Boolean = value.isLetter() || isShortcutSymbol(value)

        fun create(shortcut: String, value: String): PackDictionaryEntry? {
            val cleanShortcut = shortcut.trim().lowercase()
            val cleanValue = value.trim()
            // Only the letter keys can start composition. Digits and symbols can extend it.
            if (cleanShortcut.isEmpty() || cleanShortcut.first() !in 'a'..'z' || cleanShortcut.length > 64 ||
                cleanValue.isEmpty() || cleanValue.length > 128 ||
                !cleanShortcut.all(::isShortcutCharacter) || cleanValue.any(Char::isISOControl) ||
                cleanValue.codePoints().anyMatch { it in 0xD800..0xDFFF }) return null
            return PackDictionaryEntry(cleanShortcut, cleanValue)
        }

        // Only Han text (including mixed words such as A股) identifies a value-first row.
        // An invalid shortcut must never cause a second attempt with the columns swapped.
        fun pair(first: String, second: String): PackDictionaryEntry? =
            if (containsHan(first)) create(second, first) else create(first, second)

        fun containsHan(value: String): Boolean = value.codePoints().anyMatch {
            Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
        }
    }
}
