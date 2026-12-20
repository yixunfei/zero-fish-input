package dev.zeroinput.ime

import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.*
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import dev.zeroinput.languagepack.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest

class LanguagePackCommitTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun rerankedAndPersonalHighlightsCommitWithExactlyOneSuffix() {
        for (word in listOf("乙", "丙")) {
            for ((command, suffix) in listOf(InputCommand.SelectCandidate(0) to "", InputCommand.Space to " ",
                InputCommand.Text(".") to ".", InputCommand.LiteralText(".") to ".", InputCommand.Text("……") to "……")) {
                val editor = run(command, top = word)
                assertEquals(word + suffix, editor.commits.joinToString(""))
                assertEquals(listOf(word), editor.learned)
            }
        }
    }

    @Test fun learnOnlyTheWordIncludingItsOwnPunctuation() {
        for (command in listOf(InputCommand.Text("."), InputCommand.LiteralText("."), InputCommand.Space)) {
            val result = run(command)
            assertEquals(if (command == InputCommand.Space) "甲! " else "甲!.", result.commits.joinToString(""))
            assertEquals(listOf("甲!"), result.learned)
            assertTrue(run(command, learning = false).learned.isEmpty())
        }
    }

    @Test fun rejectedWordPreventsSeparateSuffixAndLearning() {
        for (command in listOf(InputCommand.Space, InputCommand.Text("."), InputCommand.LiteralText("."))) {
            val result = run(command, top = "乙", accept = false)
            assertTrue(result.learned.isEmpty())
            assertEquals(1, result.commits.size)
            assertTrue(result.commits.single().startsWith("乙"))
        }
    }

    @Test fun explicitRetryReplaysOnlyTheRejectedUpdateWithItsOriginalLearningValue() {
        for (rerank in listOf(false, true)) {
            for ((key, suffix) in listOf(InputCommand.Space to " ", InputCommand.Text(".") to ".",
                InputCommand.Text("……") to "……", InputCommand.LiteralText(".") to "")) {
                val editor = run(key, top = if (rerank) "乙" else null, accept = false, retry = true)
                val expected = if (rerank) "乙" else "甲!$suffix"
                assertEquals(listOf(expected, expected), editor.commits)
                assertEquals(listOf(if (rerank) "乙" else "甲!"), editor.learned)
            }
        }
    }

    @Test fun uncertainWordIsNeverRetriedOrFollowedByASuffix() {
        for (top in listOf(null, "乙")) {
            for (key in listOf(InputCommand.Space, InputCommand.Text("."), InputCommand.LiteralText("."))) {
                val result = run(key, top = top, unknown = true)
                assertEquals(1, result.commits.size)
                assertTrue(result.learned.isEmpty())
            }
        }
    }

    private fun run(
        command: InputCommand, top: String? = null, learning: Boolean = true,
        accept: Boolean = true, retry: Boolean = false, unknown: Boolean = false,
    ): Editor {
        val file = directory.newFile("pack-" + directory.root.listFiles().orEmpty().size + ".txt")
        file.writeText("a\t甲!\na\t乙\n")
        val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val manifest = LanguagePackManifest(1, "test", "Test", "zh", "1", "test",
            listOf(LanguagePackFile(file.name, hash, file.length())))
        val factory = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory.root))
        val editor = Editor(accept, top, unknown)
        InputSessionController(editor, { factory.create() }, editor,
            languagePackProvider = { factory.create() }, learnFromCommittedText = { learning }).use { session ->
            session.start(EditorInfo().apply { inputType = 1 }, InputLanguage.CHINESE, PrivacyConfiguration(), factory.packKey)
            session.handle(InputCommand.Text("a"))
            val snapshot = session.state.snapshot
            assertEquals(top ?: "甲!", snapshot.candidates[snapshot.highlightedIndex].text)
            session.handle(command)
            if (unknown) {
                session.handle(InputCommand.Space)
                session.handle(InputCommand.Enter)
                assertEquals(CommitTextResult.UNKNOWN, session.state.commitFailure)
            }
            if (retry) {
                assertEquals(CommitTextResult.REJECTED, session.state.commitFailure)
                assertTrue(editor.learned.isEmpty())
                editor.accept = true
                session.handle(InputCommand.Space)
                assertNull(session.state.commitFailure)
            }
        }
        return editor
    }

    private class Editor(var accept: Boolean, val top: String?, val unknown: Boolean) : EditorConnection, PersonalizationStore {
        val commits = mutableListOf<String>()
        val learned = mutableListOf<String>()
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { commits += text; return accept }
        override fun commitTextResult(text: String): CommitTextResult {
            if (!unknown) return super.commitTextResult(text)
            commits += text
            return CommitTextResult.UNKNOWN
        }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
            listOfNotNull(top?.let { PersonalSuggestion("fixture", it, 90, "a") })
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
            if (learningAllowed) learned += value
        }
        override fun recordUse(id: String, learningAllowed: Boolean) {
            if (learningAllowed) learned += checkNotNull(top)
        }
    }
}
