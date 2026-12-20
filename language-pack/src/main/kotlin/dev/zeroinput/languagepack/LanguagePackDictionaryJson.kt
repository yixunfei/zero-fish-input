package dev.zeroinput.languagepack

import java.io.Reader

/** Folds JSON events into bounded dictionary rows without retaining the document tree. */
internal object LanguagePackDictionaryJson {
    /** Return new rows in file order. The limit covers the entire pack, including earlier files. */
    fun read(
        reader: Reader,
        limit: Int,
        previous: Set<PackDictionaryEntry> = emptySet(),
    ): Set<PackDictionaryEntry> {
        val visitor = DictionaryVisitor(limit - previous.size, previous)
        LanguagePackJsonReader(reader, visitor, skipOversizedScalars = true).read()
        val root = checkNotNull(visitor.root)
        require(root.kind == Kind.OBJECT || root.kind == Kind.ARRAY) { "Invalid language pack dictionary" }
        return root.entries
    }

    private enum class Kind { SCALAR, OBJECT, ARRAY }
    private data class Value(val kind: Kind, val text: String? = null,
        val entries: Set<PackDictionaryEntry> = emptySet(), val pair: List<String?> = emptyList(),
        val mapped: Set<PackDictionaryEntry> = emptySet())

    private class DictionaryVisitor(
        private val limit: Int,
        private val previous: Set<PackDictionaryEntry>,
    ) : LanguagePackJsonReader.Visitor {
        private val stack = ArrayDeque<Frame>()
        var root: Value? = null
            private set

        override fun beginObject() { stack.addLast(Frame(Kind.OBJECT, limit, previous)) }
        override fun beginArray() {
            val key = stack.lastOrNull()?.takeIf { it.kind == Kind.OBJECT }?.name
            stack.addLast(Frame(Kind.ARRAY, limit, previous, key))
        }
        override fun name(value: String) { stack.last().name = value }
        override fun endObject() = complete(stack.removeLast().finish())
        override fun endArray() = complete(stack.removeLast().finish())
        // Only quoted strings supply dictionary text. Invalid fields still occupy their slot.
        override fun scalar(value: String, quoted: Boolean) =
            complete(Value(Kind.SCALAR, if (quoted) value else null))

        override fun oversizedScalar(quoted: Boolean) = complete(Value(Kind.SCALAR))

        private fun complete(value: Value) {
            if (stack.isEmpty()) root = value else stack.last().accept(value)
        }
    }

    private class Frame(
        val kind: Kind,
        private val limit: Int,
        private val previous: Set<PackDictionaryEntry>,
        private val mapKey: String? = null,
    ) {
        var name = ""
        private val entries = LinkedHashSet<PackDictionaryEntry>()
        private val mapped = LinkedHashSet<PackDictionaryEntry>()
        private val pair = ArrayList<String?>(2)
        private var hasShortcut = false
        private var hasValue = false
        private var shortcut: String? = null
        private var word: String? = null

        fun accept(value: Value) {
            if (kind == Kind.OBJECT) {
                when (name) {
                    "shortcut" -> { hasShortcut = true; shortcut = value.text }
                    "value" -> { hasValue = true; word = value.text }
                }
                when (value.kind) {
                    Kind.SCALAR -> value.text?.let { add(entries, PackDictionaryEntry.pair(name, it)) }
                    Kind.OBJECT -> merge(entries, value.entries)
                    Kind.ARRAY -> merge(entries, value.mapped)
                }
            } else {
                if (pair.size < 2) pair += value.text
                when (value.kind) {
                    Kind.OBJECT -> {
                        merge(entries, value.entries)
                        if (mapKey != null) merge(mapped, value.entries)
                    }
                    Kind.ARRAY -> if (value.pair.size == 2) {
                        val first = value.pair[0]
                        val second = value.pair[1]
                        if (first != null && second != null) add(entries, PackDictionaryEntry.pair(first, second))
                    }
                    Kind.SCALAR -> if (mapKey != null && value.text != null) {
                        add(mapped, PackDictionaryEntry.create(mapKey, value.text))
                    }
                }
            }
        }

        fun finish(): Value {
            if (kind == Kind.OBJECT && hasShortcut && hasValue) {
                entries.clear()
                val code = shortcut
                val text = word
                if (code != null && text != null) add(entries, PackDictionaryEntry.create(code, text))
            }
            return Value(kind, entries = entries, pair = pair, mapped = mapped)
        }

        private fun add(target: MutableSet<PackDictionaryEntry>, entry: PackDictionaryEntry?) {
            // Filter before even a nested candidate list can fill its remaining slots.
            if (entry != null && target.size < limit && entry !in previous) target += entry
        }

        private fun merge(target: MutableSet<PackDictionaryEntry>, values: Set<PackDictionaryEntry>) {
            for (value in values) { if (target.size >= limit) break; target += value }
        }
    }
}
