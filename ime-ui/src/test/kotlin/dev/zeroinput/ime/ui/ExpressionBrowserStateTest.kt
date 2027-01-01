package dev.zeroinput.ime.ui

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.Before
import java.io.File

class ExpressionBrowserStateTest {
    @Before fun preparePublicCatalog() {
        EmojiCatalog.install(File("src/main/assets/emoji/18.0/catalog.tsv").inputStream().use(RgiEmojiData::read))
    }

    @Test fun catalogHasDistinctBoundedUnicodeEntriesAndPopulatedPublicCategories() {
        val entries = EmojiCatalog.entries
        assertTrue(entries.count { !it.isWide } >= 350)
        assertTrue(entries.count { it.isWide } >= 150)
        assertEquals(entries.size, entries.map { it.value }.distinct().size)
        assertTrue(entries.all { it.value.length in 1..128 && it.keywords.isNotBlank() })
        for (category in EmojiCategory.entries - setOf(EmojiCategory.RECENT, EmojiCategory.FAVORITES, EmojiCategory.CUSTOM)) {
            assertTrue(entries.any { it.category == category })
        }
    }

    @Test fun chineseEnglishPinyinAndExactTextFindTheSameKaomoji() {
        for (query in listOf("开心", "happy", "KAIXIN", "^_^")) {
            assertTrue(EmojiCatalog.search(query).any { it.value == "^_^" })
        }
        assertTrue(EmojiCatalog.search("heart").any { it.value == "❤️" })
        assertTrue(EmojiCatalog.search("no-match-fixture-123").isEmpty())
    }

    @Test fun builtinEmojiAreReachableByPinyin() {
        // The main catalog carries pinyin aliases, so common emoji are reachable
        // from a pinyin keyboard alongside AdditionalEmoji and kaomoji.
        val kaixin = EmojiCatalog.search("kaixin").map { it.value }
        assertTrue(kaixin.containsAll(listOf("😀", "😃", "😄")))
        assertTrue(EmojiCatalog.search("shengqi").any { it.value == "😡" })
        assertTrue(EmojiCatalog.search("zan").any { it.value == "👍" })
        assertTrue(EmojiCatalog.search("qingzhu").any { it.value == "🎉" })
        assertTrue(EmojiCatalog.search("pingguo").any { it.value == "🍎" })
        assertTrue(EmojiCatalog.search("wanan").any { it.value == "🌙" })
        // Multi-syllable pinyin must be written joined, otherwise the substring
        // match cannot reach it; biji is the correct reading of 笔记 (not bidi).
        assertTrue(EmojiCatalog.search("yanjing").any { it.value == "👀" })
        assertTrue(EmojiCatalog.search("biji").any { it.value == "📝" })
        assertTrue(EmojiCatalog.search("zhukuanbucunzai").isEmpty())
    }

    @Test fun filteringIsIndependentOfTheSystemLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(EmojiCatalog.search("smile"), EmojiCatalog.search("SMILE"))
        } finally { Locale.setDefault(original) }
    }

    @Test fun kaomojiSubtagsRemainScopedWhileSearching() {
        val state = ExpressionBrowserState()
        state.category = EmojiCategory.KAOMOJI
        state.group = KaomojiGroup.SAD
        assertTrue(state.visible().all { it.group == KaomojiGroup.SAD })
        state.searchActive = true
        state.append("happy")
        assertTrue(state.visible().isEmpty())
    }

    @Test fun recentsKeepOrderAndDropRemovedCustomEntriesAndDuplicates() {
        val state = ExpressionBrowserState()
        val custom = custom()
        state.renderPersonal(true, PersonalExpressionsUi(listOf(custom)), listOf(custom.value, "😀", custom.value, "removed-fixture"))
        state.category = EmojiCategory.RECENT
        assertEquals(listOf(custom.value, "😀"), state.visible().map { it.value })
        state.renderPersonal(true, PersonalExpressionsUi(), listOf(custom.value, "😀"))
        assertEquals(listOf("😀"), state.visible().map { it.value })
    }

    @Test fun historyUpdatesOnlyRefreshRecentButAreAvailableAfterChangingCategory() {
        val state = ExpressionBrowserState()
        val personal = PersonalExpressionsUi(listOf(custom()))
        assertTrue(state.renderPersonal(true, personal, emptyList()))
        state.searchActive = true
        state.append("fixture")
        for (category in EmojiCategory.entries - EmojiCategory.RECENT) {
            state.category = category
            assertFalse(state.renderPersonal(true, personal.copy(), emptyList()))
            assertFalse(state.renderPersonal(true, personal.copy(), listOf(custom().value)))
        }
        state.category = EmojiCategory.RECENT
        assertEquals(listOf(custom()), state.visible())
        assertFalse(state.renderPersonal(true, personal, listOf(custom().value, custom().value)))
        assertTrue(state.renderPersonal(true, personal, emptyList()))
        assertTrue(state.visible().isEmpty())
    }

    @Test fun privacyCustomEditsAndFavoriteOrderStillRefreshTheGrid() {
        val state = ExpressionBrowserState()
        state.category = EmojiCategory.FAVORITES
        val data = PersonalExpressionsUi(listOf(custom()), linkedSetOf("😀", "😃"))
        assertTrue(state.renderPersonal(true, data, emptyList()))
        val reordered = data.copy(favorites = linkedSetOf("😃", "😀"))
        assertTrue(state.renderPersonal(true, reordered, emptyList()))
        assertEquals(listOf("😃", "😀"), state.visible().map { it.value })
        val edited = reordered.copy(custom = listOf(custom().copy(name = "Updated")))
        assertTrue(state.renderPersonal(true, edited, emptyList()))
        assertTrue(state.renderPersonal(true, edited.copy(favorites = emptySet()), emptyList()))
        assertTrue(state.renderPersonal(false, edited, emptyList()))
        assertTrue(state.visible().isEmpty())
        assertFalse(state.renderPersonal(false, data, listOf("😀")))
    }

    @Test fun privacyRevocationDropsFavoritesCustomRecentsAndTheQuery() {
        val state = ExpressionBrowserState()
        val custom = custom()
        state.renderPersonal(true, PersonalExpressionsUi(listOf(custom), setOf(custom.value, "😀")), listOf(custom.value))
        state.searchActive = true
        state.append("fixture")
        state.renderPersonal(false, PersonalExpressionsUi(listOf(custom), setOf("😀")), listOf("😀"))
        assertEquals("", state.query)
        for (category in listOf(EmojiCategory.RECENT, EmojiCategory.FAVORITES, EmojiCategory.CUSTOM)) {
            state.category = category
            assertTrue(state.visible().isEmpty())
        }
        state.category = EmojiCategory.SMILEYS
        assertFalse(state.visible().isEmpty())
    }

    @Test fun favoritesShowBothBuiltinAndCustomAndCanBeSearched() {
        val state = ExpressionBrowserState()
        val custom = custom()
        state.renderPersonal(true, PersonalExpressionsUi(listOf(custom), setOf(custom.value, "😀")), emptyList())
        state.category = EmojiCategory.FAVORITES
        assertEquals(setOf(custom.value, "😀"), state.visible().map { it.value }.toSet())
        state.searchActive = true
        state.append("fixture")
        assertEquals(listOf(custom), state.visible())
    }

    @Test fun mixedFavoritesFollowSelectionOrderIncludingRefavoriting() {
        val state = ExpressionBrowserState().apply { category = EmojiCategory.FAVORITES }
        val first = custom()
        val second = first.copy(value = "(second-fixture)")
        val custom = listOf(first, second)
        val order = linkedSetOf(second.value, "😀", first.value)
        fun checkOrder() {
            assertTrue(state.renderPersonal(true, PersonalExpressionsUi(custom, order), emptyList()))
            assertEquals(order.toList(), state.visible().map { it.value })
        }
        checkOrder()
        order.remove(second.value)
        order.add(second.value)
        checkOrder()
    }

    @Test fun searchInputUsesTheDraftUtf16BudgetAndKeepsSurrogatesIntact() {
        val state = ExpressionBrowserState()
        state.searchActive = true
        state.append("😀".repeat(80))
        assertEquals("😀".repeat(32), state.query)
        state.backspace()
        assertEquals("😀".repeat(31), state.query)
        state.append("a😀")
        assertEquals("😀".repeat(31) + "a", state.query)
        state.append("b")
        assertEquals(64, state.query.length)
        state.clearSession()
        assertEquals("", state.query)
        assertFalse(state.searchActive)
    }

    @Test fun overflowKeepsTheWholeProjectionButDoesNotSearchATruncatedQuery() {
        val state = ExpressionBrowserState().apply { searchActive = true }
        val full = " ".repeat(64)
        state.replaceQuery(full + "😀")
        assertTrue(state.overLimit)
        assertEquals(full + "😀", state.query)
        assertTrue(state.visible().isEmpty())
        state.backspace()
        assertFalse(state.overLimit)
        assertEquals(full, state.query)
        assertFalse(state.visible().isEmpty())
        state.replaceQuery(full + "a")
        state.clearSession()
        assertFalse(state.overLimit)
    }

    private fun custom() = EmojiEntry("(public-fixture)", EmojiCategory.CUSTOM, "fixture hello",
        KaomojiGroup.GREETINGS, "fixture-id", "Greeting")
}
