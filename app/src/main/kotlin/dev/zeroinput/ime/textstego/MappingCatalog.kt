package dev.zeroinput.ime.textstego

import android.content.Context
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.stego.LanguageMapping
import org.json.JSONArray
import org.json.JSONException

data class NamedMapping(val name: String, val symbols: List<String>, val formatVersion: Int = 1) {
    val codec = LanguageMapping(symbols, formatVersion)

    init {
        require(name.length in 1..32 && name.isNotBlank() && name.none(Char::isISOControl))
    }
}

internal object MappingCatalog {
    const val MAX_CUSTOM = 12
    private val legacyPresets = listOf(
        listOf("呜", "嗷", "汪", "～"), listOf("喵", "呜", "吆", "嗷"),
        (0xE0061..0xE0064).map { String(Character.toChars(it)) },
        listOf("(^o^)", "(>_<)", "(^_^)", "(o_o)"), listOf("0", "1", "2", "3"), listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ"),
    )
    private val expandedPresets = listOf(
        listOf("汪", "嗷", "呜", "吠", "哼", "嚎", "嗥", "唔", "喔", "哦", "哈", "呵", "啊", "咕", "唧", "嘤"),
        listOf("喵", "咪", "呜", "噜", "咕", "哈", "嘶", "嗷", "呼", "嗯", "哼", "啾", "哇", "喔", "呃", "嘤"),
        (0xE0061..0xE0070).map { String(Character.toChars(it)) },
        listOf("(^o^)", "(>_<)", "(^_^)", "(o_o)", "(^.^)", "(T_T)", "(x_x)", "(u_u)",
            "(@_@)", "(=_=)", "(^w^)", "(;_;)", "(^3^)", "(^v^)", "(OwO)", "(>_>)"),
        "0123456789abcdef".map(Char::toString),
        listOf("Ⅰ", "Ⅱ", "Ⅲ", "Ⅳ", "Ⅴ", "Ⅵ", "Ⅶ", "Ⅷ", "Ⅸ", "Ⅹ", "Ⅺ", "Ⅻ", "Ⅼ", "Ⅽ", "Ⅾ", "Ⅿ"),
    )

    private fun names(context: Context) = context.resources.getStringArray(R.array.stego_mapping_names).toList()

    fun nameAvailable(context: Context, name: String, custom: List<NamedMapping>, editingIndex: Int): Boolean =
        name !in names(context) && custom.indices.none { it != editingIndex && custom[it].name == name }

    // A saved name may match a preset after a locale change. Keep the label out of persisted names.
    class Choice(val name: String, val codec: LanguageMapping)

    fun choices(context: Context, custom: List<NamedMapping>) =
        names(context).zip(expandedPresets) { name, symbols -> Choice(name, LanguageMapping(symbols, 2)) } +
            custom.map { Choice(context.getString(R.string.stego_mapping_custom, it.name), it.codec) }

    fun dictionaries(context: Context, custom: List<NamedMapping>) =
        (choices(context, custom).map(Choice::codec) +
            names(context).zip(legacyPresets).map { (_, symbols) -> LanguageMapping(symbols) })
            .distinctBy { it.formatVersion to it.tokens }

    fun serialize(values: List<NamedMapping>): String {
        require(values.size <= MAX_CUSTOM && values.all { it.formatVersion == 1 } &&
            values.distinctBy { it.name }.size == values.size)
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
