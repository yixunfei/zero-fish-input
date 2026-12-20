package dev.zeroinput.ime

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.english.EnglishInputEngine
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.ime.settings.KeyboardAppearanceActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.KeyboardPanel
import dev.zeroinput.languagepack.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class KeyboardSymbolCommitTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun symbolsContinueMatchingPackCodesBeyondTheFirstEightCandidates() {
        for (symbol in listOf("-", "_", "9", "'")) {
            withPanel(pack = dictionary("zh")) { panel, session, editor ->
                panel.hit("a")
                assertEquals(8, session.state.snapshot.candidates.size)
                assertFalse(session.state.snapshot.candidates.any { it.text == "丁" })
                panel.symbol(symbol)
                panel.hit("ABC")
                panel.hit("b")
                assertTrue(editor.commits.isEmpty())
                assertEquals("a" + symbol + "b", session.state.snapshot.rawInput)
                assertEquals("丁", session.state.snapshot.candidates.single().text)
                session.handle(InputCommand.SelectCandidate(0))
                panel.setComposing(false)
                panel.symbol("-")
                assertEquals(listOf("丁", "-"), editor.commits)
            }
        }
    }

    @Test fun unmatchedSymbolsFinishThePackWord() {
        for (symbol in listOf("-", "_", "9", "'")) {
            withPanel(pack = dictionary("zh")) { panel, session, editor ->
                panel.hit("x")
                panel.symbol(symbol)
                assertEquals("甲$symbol", editor.commits.joinToString(""))
                assertFalse(session.state.snapshot.isComposing)
            }
        }
    }

    @Test fun pendingPackDiscoveryKeepsTheActiveEnginesApostrophe() {
        withPanel(InputLanguage.ENGLISH, dictionary("en"), waiting = true) { panel, session, editor ->
            assertNotNull(session.state.languagePackKey)
            panel.hit("i")
            panel.symbol("'")
            assertEquals("i'", session.state.snapshot.rawInput)
            assertTrue(editor.commits.isEmpty())
        }
    }

    @Test fun numericAndSymbolPagesInsertInitialDigitsButCanContinueAMatchingCode() {
        for (language in InputLanguage.entries) {
            val pack = dictionary(if (language == InputLanguage.CHINESE) "zh" else "en")
            for (page in listOf("123", "›")) {
                withPanel(language, pack) { panel, session, editor ->
                    fun digit() {
                        panel.hit("?123")
                        panel.hit(page)
                        panel.hit("9")
                        panel.hit("ABC")
                    }
                    digit()
                    assertEquals(listOf("9"), editor.commits)
                    assertFalse(session.state.snapshot.isComposing)
                    panel.symbol("-")
                    panel.hit("ABC")
                    panel.symbol("_")
                    panel.hit("ABC")
                    assertEquals(listOf("9", "-", "_"), editor.commits)
                    panel.hit("a")
                    digit()
                    panel.hit("b")
                    assertEquals("a9b", session.state.snapshot.rawInput)
                    assertTrue(session.state.snapshot.candidates.any { it.text == "丁" })
                    assertEquals(listOf("9", "-", "_"), editor.commits)
                }
            }
        }
    }

    @Implements(KeyEvent::class)
    class PackKey {
        var unicode = 0
        @Implementation fun getUnicodeChar() = unicode
    }

    @Test
    @Config(shadows = [PackKey::class])
    fun hardwareDigitsOnlyExtendAReachablePackCode() {
        val rows = (1..8).joinToString("") { "az$it\t前$it\n" } + "a９b\t全角\na١b\t非西文\na9b\t丁\n"
        for (language in InputLanguage.entries) {
            val pack = dictionary(if (language == InputLanguage.CHINESE) "zh" else "en", rows)
            for (digit in listOf('９', '١', '9')) {
                withPanel(language, pack) { panel, session, editor ->
                    val router = HardwareKeyRouter(panel.onAction)
                    fun type(key: Int, ch: Char) {
                        val press = KeyEvent(KeyEvent.ACTION_DOWN, key)
                        Shadow.extract<PackKey>(press).unicode = ch.code
                        assertTrue(router.down(press, bound = true, isolated = false, canNavigateBack = false))
                        assertEquals(HardwareKeyRouter.Release.CONSUME,
                            router.up(KeyEvent.changeAction(press, KeyEvent.ACTION_UP)))
                    }
                    type(KeyEvent.KEYCODE_A, 'a')
                    assertFalse(session.state.snapshot.candidates.any { it.text == "丁" })
                    type(KeyEvent.KEYCODE_9, digit)
                    assertEquals(digit == '9', session.state.snapshot.isComposing)
                    type(KeyEvent.KEYCODE_B, 'b')
                    val candidates = session.state.snapshot.candidates
                    if (digit == '9') {
                        val index = candidates.indexOfFirst { it.text == "丁" }
                        assertTrue(index >= 0)
                        session.handle(InputCommand.SelectCandidate(index))
                        assertEquals(listOf("丁"), editor.commits)
                    } else {
                        assertTrue(editor.commits.joinToString("").endsWith(digit))
                        assertTrue(candidates.none { it.text in listOf("全角", "非西文", "丁") })
                    }
                }
            }
        }
    }

    @Test fun englishPackCanContinueACodeFromTheSymbolsPage() {
        withPanel(InputLanguage.ENGLISH, dictionary("en")) { panel, session, editor ->
            panel.hit("a")
            panel.symbol("-")
            panel.hit("ABC")
            panel.hit("b")
            assertTrue(editor.commits.isEmpty())
            assertTrue(session.state.snapshot.candidates.any { it.text == "丁" })
        }
    }

    @Test fun bothEnglishPeriodKeysLearnOnlyTheAcceptedSpelling() {
        for (symbols in listOf(false, true)) {
            for ((accept, learn) in listOf(true to true, false to true, true to false)) {
                withPanel(InputLanguage.ENGLISH, learn = learn) { panel, _, editor ->
                    editor.accept = accept
                    "hello".forEach { panel.hit(it.toString()) }
                    if (symbols) panel.symbol(".") else panel.hit(".")
                    assertEquals(if (symbols && !accept) "hello" else "hello.", editor.commits.joinToString(""))
                    assertEquals(if (accept && learn) listOf("hello") else emptyList(), editor.learned)
                }
            }
        }
    }

    private fun dictionary(tag: String, rows: String? = null): LanguagePackEngineFactory {
        val file = directory.newFile("dict-" + directory.root.listFiles().orEmpty().size + ".txt")
        file.writeText(rows ?: "9\t跳过\n9b\t跳过\n-b\t跳过\n_b\t跳过\n'b\t跳过\n" +
            (1..8).joinToString("") { "a$it\t前$it\n" } +
            "a-b\t丁\na_b\t丁\na9b\t丁\na'b\t丁\nx\t甲\n")
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = LanguagePackManifest(1, "test", "Test", tag, "1", "test",
            listOf(LanguagePackFile(file.name, hash, file.length())))
        return LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory.root))
    }

    private fun withPanel(
        language: InputLanguage = InputLanguage.CHINESE, pack: LanguagePackEngineFactory? = null,
        learn: Boolean = true, waiting: Boolean = false,
        run: (KeyboardPanel, InputSessionController, Editor) -> Unit,
    ) {
        val page = Robolectric.buildActivity(KeyboardAppearanceActivity::class.java).setup()
        try {
            val editor = Editor()
            val panel = KeyboardPanel(page.get())
            page.get().setContentView(panel)
            panel.setLanguage(language, pack != null)
            InputSessionController(editor, { EnglishInputEngine(listOf("hello")) }, editor,
                languagePackProvider = { if (waiting) null else pack?.create() },
                languagePackDiscoveryComplete = { !waiting }, learnFromCommittedText = { learn }).use { session ->
                session.start(EditorInfo().apply { inputType = 1 }, language, PrivacyConfiguration(), pack?.packKey)
                panel.onAction = { key ->
                    session.handle(when (key) {
                        is KeyboardAction.Text -> InputCommand.Text(key.value)
                        is KeyboardAction.LiteralText -> InputCommand.LiteralText(key.value)
                        is KeyboardAction.PairedText -> InputCommand.PairedText(key.opening, key.closing)
                        else -> error("Unexpected key")
                    })
                    panel.setComposing(session.state.snapshot.isComposing)
                }
                run(panel, session, editor)
            }
        } finally { page.pause().stop().destroy() }
    }

    private fun KeyboardPanel.symbol(value: String) {
        hit("?123")
        if (value == "_" || value == "9") hit("›")
        hit(value)
    }

    private fun KeyboardPanel.hit(value: String) {
        fun find(view: View): View? = when (view) {
            is TextView -> view.takeIf { it.text.toString() == value }
            is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
            else -> null
        }
        assertTrue(checkNotNull(find(this)).performClick())
    }

    private class Editor : EditorConnection, PersonalizationStore {
        var accept = true
        val commits = mutableListOf<String>()
        val learned = mutableListOf<String>()
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { commits += text; return accept }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
            if (learningAllowed) learned += value
        }
        override fun recordUse(id: String, learningAllowed: Boolean) = Unit
    }
}
