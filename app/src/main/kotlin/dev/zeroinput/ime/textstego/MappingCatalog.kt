package dev.zeroinput.ime.textstego

import android.content.Context
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.stego.LanguageMapping
import org.json.JSONArray
import org.json.JSONException

data class NamedMapping(val name: String, val symbols: List<String>) {
    val codec = LanguageMapping(symbols)

    init {
        require(name.length in 1..32 && name.isNotBlank() && name.none(Char::isISOControl))
    }
}

internal object MappingCatalog {
    const val MAX_CUSTOM = 12
    private val presets = listOf(
        listOf("呜", "嗷", "汪", "～"), listOf("喵", "呜", "吆", "嗷"),
        (0xE0061..0xE0064).map { String(Character.toChars(it)) },
        listOf("(^o^)", "(>_<)", "(^_^)", "(o_o)"), listOf("0", "1", "2", "3"), listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ"),
    )

    fun choices(context: Context, custom: List<NamedMapping>) =
        context.resources.getStringArray(R.array.stego_mapping_names).zip(presets).map { (name, symbols) ->
            NamedMapping(name, symbols)
        } + custom

    fun serialize(values: List<NamedMapping>): String {
        require(values.size <= MAX_CUSTOM && values.distinctBy { it.name }.size == values.size)
        return JSONArray().apply {
            values.forEach { put(JSONArray(listOf(it.name) + it.codec.tokens)) }
        }.toString()
    }

    fun read(text: String?): List<NamedMapping> {
        if (text == null || text.length > 8192) return emptyList()
        return try {
            val rows = JSONArray(text)
            require(rows.length() <= MAX_CUSTOM)
            List(rows.length()) { index ->
                val row = rows.getJSONArray(index)
                require(row.length() == 5 && (0..4).all { row.get(it) is String })
                NamedMapping(row.getString(0), (1..4).map(row::getString))
            }.also { require(it.distinctBy(NamedMapping::name).size == it.size) }
        } catch (_: JSONException) { emptyList() }
        catch (_: IllegalArgumentException) { emptyList() }
    }
}
