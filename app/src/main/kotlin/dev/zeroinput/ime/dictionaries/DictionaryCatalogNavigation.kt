package dev.zeroinput.ime.dictionaries

internal data class CatalogPage(
    val source: DictionarySource,
    val address: String?,
    val downloads: List<CatalogItem>,
    val links: List<CatalogItem>,
    val navigation: Boolean,
    val offset: Int = 0,
    val scrollY: Int = 0,
    private val otherOffset: Int = 0,
    private val otherScrollY: Int = 0,
) {
    fun switchList(currentScrollY: Int): CatalogPage = copy(
        navigation = !navigation,
        offset = otherOffset,
        scrollY = otherScrollY,
        otherOffset = offset,
        otherScrollY = currentScrollY,
    )
}

internal class DictionaryCatalogNavigation {
    private val history = java.util.ArrayDeque<CatalogPage>()
    var source: DictionarySource? = null
        private set
    var page: CatalogPage? = null
        private set

    /** Save the page before leaving it. An error or cancellation may never deliver its child. */
    fun begin(source: DictionarySource, address: String?, scrollY: Int): Boolean {
        val previous = page
        if (previous != null && previous.source == source) {
            if (previous.address == address) return false
            remember(previous, scrollY)
        }
        this.source = source
        page = null
        return true
    }

    fun beginInstall(source: DictionarySource, item: CatalogItem, scrollY: Int): Boolean {
        val current = page ?: return false
        if (current.source != source || current.navigation || item !in current.downloads) return false
        remember(current, scrollY)
        page = null
        return true
    }

    private fun remember(previous: CatalogPage, scrollY: Int) {
        if (history.size == MAX_HISTORY) history.removeFirst()
        history.addLast(previous.copy(scrollY = scrollY))
    }

    fun display(value: CatalogPage) {
        source = value.source
        page = value
    }

    fun back(scrollY: Int = page?.scrollY ?: 0): CatalogPage? {
        val current = page
        return if (current?.navigation == true && current.downloads.isNotEmpty()) {
            current.switchList(scrollY)
        } else history.pollLast()
    }

    fun clear() {
        history.clear()
        page = null
        source = null
    }

    private companion object { const val MAX_HISTORY = 16 }
}
