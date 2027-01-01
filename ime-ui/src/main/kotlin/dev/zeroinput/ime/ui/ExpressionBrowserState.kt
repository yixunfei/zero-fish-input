package dev.zeroinput.ime.ui

/** Bounded, in-memory filtering only. The host owns all personal data access. */
internal class ExpressionBrowserState {
    var category = EmojiCategory.SMILEYS
    var group: KaomojiGroup? = null
    var searchActive = false
    var query = ""
        private set
    val overLimit get() = query.length > EmojiPanelView.MAX_QUERY_UNITS
    var personalizationAllowed = false
        private set
    var personal = PersonalExpressionsUi()
        private set
    private var recent = emptyList<String>()

    /** Always retain the latest permitted history. Return whether the current grid needs refreshing. */
    fun renderPersonal(allowed: Boolean, data: PersonalExpressionsUi, values: List<String>): Boolean {
        val nextRecent = if (allowed) values.take(128).distinct() else emptyList()
        // Favorites are displayed in iteration order, which Set.equals ignores.
        val libraryChanged = allowed && (personal.custom != data.custom ||
            personal.favorites.toList() != data.favorites.toList())
        val refresh = personalizationAllowed != allowed || libraryChanged ||
            (category == EmojiCategory.RECENT && recent != nextRecent)
        if (!allowed && personalizationAllowed) clearQuery()
        personalizationAllowed = allowed
        if (!allowed) personal = PersonalExpressionsUi()
        else if (libraryChanged) personal = PersonalExpressionsUi(data.custom.toList(), data.favorites.toSet())
        recent = nextRecent
        return refresh
    }

    fun append(value: String) {
        if (!searchActive) return
        val room = EmojiPanelView.MAX_QUERY_UNITS - query.length
        if (room <= 0) return
        query += value.take(room).dropLastWhile { it.isHighSurrogate() }
    }

    fun backspace() {
        if (searchActive && query.isNotEmpty()) query = query.substring(0, query.offsetByCodePoints(query.length, -1))
    }

    fun clearQuery() { query = "" }

    // The bounded draft may transiently include an uncommitted preedit. Keep the
    // entire projection for the caret, but never filter against a partial query.
    fun replaceQuery(value: String) { query = if (searchActive) value else "" }

    /** Capture on the UI thread; resolve on the panel worker without retaining this mutable state. */
    fun request() = ExpressionQuery(EmojiCatalog.snapshot, category, group, searchActive, query, personal, recent)

    fun visible(): List<EmojiEntry> = request().resolve()

    fun clearSession() {
        renderPersonal(false, PersonalExpressionsUi(), emptyList())
        query = ""
        searchActive = false
    }
}

internal data class ExpressionQuery(
    val catalog: EmojiCatalogSnapshot,
    val category: EmojiCategory,
    val group: KaomojiGroup?,
    val searchActive: Boolean,
    val query: String,
    val personal: PersonalExpressionsUi,
    val recent: List<String>,
) {
    fun resolve(): List<EmojiEntry> {
        if (query.length > EmojiPanelView.MAX_QUERY_UNITS) return emptyList()
        val source = when {
            category == EmojiCategory.RECENT || category == EmojiCategory.FAVORITES -> {
                val custom = personal.custom.associateBy(EmojiEntry::value)
                val ordered = if (category == EmojiCategory.RECENT) recent else personal.favorites
                ordered.mapNotNull { custom[it] ?: catalog.find(it) }
            }
            category == EmojiCategory.CUSTOM -> personal.custom
            category == EmojiCategory.KAOMOJI ->
                (catalog.categories[EmojiCategory.KAOMOJI].orEmpty() + personal.custom)
                    .filter { group == null || it.group == group }
            searchActive -> catalog.entries + personal.custom
            else -> catalog.categories[category].orEmpty()
        }
        return if (searchActive) EmojiCatalog.search(query, source) else source
    }
}
