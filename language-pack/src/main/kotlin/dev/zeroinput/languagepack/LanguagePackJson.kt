package dev.zeroinput.languagepack

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.requiredInteger(name: String): Long = when (val value = opt(name)) {
    is Int -> value.toLong()
    is Long -> value
    is java.math.BigDecimal -> try { value.longValueExact() } catch (_: ArithmeticException) {
        throw IllegalArgumentException("Invalid integer field")
    }
    else -> throw IllegalArgumentException("Invalid integer field")
}

/** Manifests are small bounded documents; dictionary values use streaming events directly. */
internal object LanguagePackJson {
    fun parse(document: String): Any {
        val tree = Tree()
        LanguagePackJsonReader(document.reader(), tree).read()
        return checkNotNull(tree.root)
    }

    // Retain numeric tokens exactly. Android's JSONTokener converts decimals to Double.
    private class Tree : LanguagePackJsonReader.Visitor {
        private val containers = ArrayDeque<Any>()
        private var key = ""
        var root: Any? = null
            private set

        override fun name(value: String) { key = value }
        override fun beginObject() = begin(JSONObject())
        override fun beginArray() = begin(JSONArray())
        override fun endObject() { containers.removeLast() }
        override fun endArray() { containers.removeLast() }

        override fun scalar(value: String, quoted: Boolean) {
            append(if (quoted) value else when (value) {
                "null" -> JSONObject.NULL
                "true" -> true
                "false" -> false
                else -> value.toLongOrNull() ?: value.toBigDecimal()
            })
        }

        private fun begin(container: Any) {
            append(container)
            containers.addLast(container)
        }

        private fun append(value: Any) {
            when (val parent = containers.lastOrNull()) {
                is JSONObject -> parent.put(key, value)
                is JSONArray -> parent.put(value)
                else -> root = value
            }
        }
    }
}
