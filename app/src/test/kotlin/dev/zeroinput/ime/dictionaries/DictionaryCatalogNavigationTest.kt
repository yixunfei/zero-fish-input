package dev.zeroinput.ime.dictionaries

import org.junit.Assert.*
import org.junit.Test

class DictionaryCatalogNavigationTest {
    private val source = DictionarySource.QQ
    private val downloads = (1..65).map { CatalogItem("$it", "Item $it", "download/$it") }
    private val links = (1..70).map { CatalogItem("$it", "Category $it", "list/$it", category = true) }

    @Test fun toggleAndBackRestoreBothLocalPositionsWithoutStartingAnotherRequest() {
        val navigation = DictionaryCatalogNavigation()
        val downloadsPage = CatalogPage(source, null, downloads, links, navigation = false, offset = 64)
        navigation.display(downloadsPage)
        val firstCategories = downloadsPage.switchList(80)
        assertTrue(firstCategories.navigation)
        assertEquals(0, firstCategories.offset)
        assertEquals(0, firstCategories.scrollY)
        val nextCategories = firstCategories.copy(offset = 64)
        navigation.display(nextCategories)
        val back = checkNotNull(navigation.back(220))
        assertEquals(nextCategories.switchList(220), back)
        assertFalse(back.navigation)
        assertSame(downloads, back.downloads)
        assertEquals("65", back.downloads[back.offset].id)
        assertEquals(80, back.scrollY)
        navigation.display(back)
        assertNull(navigation.back())
        val categories = back.switchList(90)
        assertEquals(64, categories.offset)
        assertEquals(220, categories.scrollY)
        navigation.display(categories)
        assertTrue(navigation.begin(source, links.last().address, 300))
        val parent = checkNotNull(navigation.back())
        assertEquals(300, parent.scrollY)
        assertEquals(90, parent.switchList(300).scrollY)
    }
}
