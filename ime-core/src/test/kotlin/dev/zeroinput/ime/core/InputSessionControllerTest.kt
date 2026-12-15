package dev.zeroinput.ime.core

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.CandidateTextNormalizer
import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.EngineUpdate
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.NextWordPredictor
import dev.zeroinput.engine.api.NextWordSuggestion
import dev.zeroinput.engine.api.PageDirection
import dev.zeroinput.engine.api.PersonalFrequencyStore
import dev.zeroinput.engine.api.PersonalSuggestion
import dev.zeroinput.engine.api.PersonalizationStore
import dev.zeroinput.engine.api.ReadingSelectionEngine
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputSessionControllerTest {
    @Test fun `native linkage failure preserves preedit and routes the key to the editor`() {
        val delegate = TestEngine()
        var fail = false
        var closed = false
        val engine = object : InputEngine by delegate {
            override fun handle(key: EngineKey): EngineUpdate {
                if (fail) throw UnsatisfiedLinkError("public fixture")
                return delegate.handle(key)
            }
            override fun close() { closed = true; throw UnsatisfiedLinkError("public cleanup fixture") }
        }
        val connection = RecordingConnection()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        fail = true
        controller.handle(InputCommand.Text("x"))
        assertEquals(listOf("ni", "x"), connection.commits)
        assertTrue(closed)
        controller.handle(InputCommand.Text("y"))
        assertEquals(listOf("ni", "x", "y"), connection.commits)
        controller.close()
    }

    @Test fun `cancellation and fatal engine failures do not commit preedit or replay the key`() {
        for (failure in listOf(java.util.concurrent.CancellationException(), AssertionError("fixture"))) {
            val delegate = TestEngine()
            var fail = false
            val engine = object : InputEngine by delegate {
                override fun handle(key: EngineKey): EngineUpdate {
                    if (fail) throw failure
                    return delegate.handle(key)
                }
            }
            val connection = RecordingConnection()
            val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni"))
            val before = controller.state.snapshot
            fail = true
            org.junit.Assert.assertThrows(failure.javaClass) { controller.handle(InputCommand.Text("x")) }
            assertTrue(connection.commits.isEmpty())
            assertEquals(before, controller.state.snapshot)
            controller.close()
        }
    }

    @Test fun `direct language and pack changes preserve preedit and rejected commits keep the old engine`() {
        for (pack in listOf(null, "fixture@1")) {
            var accepts = false
            val commits = mutableListOf<String>()
            val connection = object : RecordingConnection() {
                override fun commitText(text: String): Boolean {
                    if (!accepts) return false
                    commits += text
                    return true
                }
            }
            val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni"))
            val before = controller.state
            controller.setLanguage(InputLanguage.ENGLISH, pack)
            assertEquals(before.copy(directCommitFailure = CommitTextResult.REJECTED), controller.state)
            accepts = true
            controller.setLanguage(InputLanguage.ENGLISH, pack)
            assertEquals(listOf("ni"), commits)
            assertEquals(InputLanguage.ENGLISH, controller.state.language)
            controller.close()
        }
    }

    @Test fun `fatal rendering failure propagates without committing or retiring the engine`() {
        var failure: Error? = null
        val connection = RecordingConnection()
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization(),
            onStateChanged = { failure?.let { throw it } })
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        failure = AssertionError("fixture")
        org.junit.Assert.assertThrows(AssertionError::class.java) { controller.handle(InputCommand.Text("ni")) }
        assertTrue(connection.commits.isEmpty())
        failure = null
        controller.handle(InputCommand.Text("hao"))
        assertEquals("nihao", controller.state.snapshot.rawInput)
        controller.close()
    }

    @Test fun `a declined key that cleared the engine cannot lose rejected preedit on the next keystroke`() {
        for (key in listOf(InputCommand.Text("¥"), InputCommand.Space, InputCommand.Backspace)) {
            var preedit = ""
            var accept = false
            var deletes = 0
            val connection = object : RecordingConnection() {
                override fun setComposingText(text: String) { preedit = text }
                override fun commitText(text: String): Boolean {
                    commits += text
                    if (accept) preedit = ""
                    return accept
                }
                override fun deleteBeforeCursor() { deletes++ }
            }
            val store = RecordingPersonalization()
            InputSessionController(connection, { ClearingUnconsumedEngine() }, store).use { controller ->
                controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
                controller.handle(InputCommand.Text("ni"))
                val before = controller.state.snapshot
                controller.handle(key)
                assertEquals("ni", preedit)
                assertEquals(before.rawInput, controller.state.snapshot.rawInput)
                assertEquals(before.composition, controller.state.snapshot.composition)
                accept = true
                controller.handle(InputCommand.Text("x"))
                assertEquals("ni", preedit)
                controller.switchLanguage()
                assertEquals(InputLanguage.CHINESE, controller.state.language)
                assertEquals(listOf("ni"), connection.commits)
                assertEquals(CommitTextResult.REJECTED, controller.state.commitFailure)
                controller.recoverPendingCommit(controller.state, CommitRecoveryAction.RETRY)
                assertEquals(listOf("ni", "ni"), connection.commits)
                assertEquals(0, deletes)
                assertFalse(controller.state.snapshot.isComposing)
                assertTrue(store.learned.isEmpty())
                controller.handle(InputCommand.Text("x"))
                assertEquals("x", preedit)
            }
        }
    }

    @Test fun `declining a key without clearing the engine keeps rejected input editable`() {
        val connection = object : RecordingConnection() {
            override fun commitText(text: String) = false
        }
        InputSessionController(connection, { ClearingUnconsumedEngine(clear = false) }, RecordingPersonalization()).use { controller ->
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni"))
            val before = controller.state.snapshot
            controller.handle(InputCommand.Text("¥"))
            assertEquals(before, controller.state.snapshot)
            assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
            controller.handle(InputCommand.Text("x"))
            assertEquals("nix", controller.state.snapshot.rawInput)
        }
    }

    @Test fun `rejected or uncertain direct input reports feedback without opening a retry`() {
        val attempts = mutableListOf<String>()
        var result = CommitTextResult.REJECTED
        val connection = object : RecordingConnection() {
            override fun commitTextResult(text: String): CommitTextResult {
                attempts += text
                return result
            }
            override fun commitPairedTextResult(text: String, cursorOffset: Int) = commitTextResult(text)
        }
        InputSessionController(connection, { ClearingUnconsumedEngine() }, RecordingPersonalization()).use { controller ->
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.LiteralText("!"))
            assertEquals(CommitTextResult.REJECTED, controller.state.directCommitFailure)
            assertEquals(null, controller.state.commitFailure)
            result = CommitTextResult.UNKNOWN
            controller.handle(InputCommand.PairedText("(", ")"))
            assertEquals(CommitTextResult.UNKNOWN, controller.state.directCommitFailure)
            assertEquals(null, controller.state.commitFailure)
            result = CommitTextResult.ACCEPTED
            controller.handle(InputCommand.Text("¥"))
            assertEquals(null, controller.state.directCommitFailure)
            assertEquals(listOf("!", "()", "¥"), attempts)
        }
    }

    @Test fun `rejected enter preserves preedit and allows retry`() {
        var accept = false
        var preedit = ""
        val commits = mutableListOf<String>()
        val connection = object : RecordingConnection() {
            override fun setComposingText(text: String) { preedit = text }
            override fun commitText(text: String): Boolean {
                if (!accept) return false
                commits += text
                preedit = ""
                return true
            }
        }
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        val before = controller.state.snapshot
        controller.handle(InputCommand.Enter)
        assertEquals("ni", preedit)
        assertEquals(before, controller.state.snapshot)
        accept = true
        controller.handle(InputCommand.Text("hao"))
        controller.handle(InputCommand.Enter)
        assertEquals(listOf("nihao"), commits)
        assertFalse(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test fun `rejected fallback composition does not delete editor text or append a key`() {
        for (command in listOf(InputCommand.Backspace, InputCommand.Space, InputCommand.LiteralText("4"))) {
            val attempts = mutableListOf<String>()
            var deletes = 0
            val connection = object : RecordingConnection() {
                override fun commitText(text: String): Boolean { attempts += text; return false }
                override fun deleteBeforeCursor() { deletes++ }
            }
            val controller = InputSessionController(connection, { UnconsumingEngine("ni") }, RecordingPersonalization())
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni"))
            val before = controller.state.snapshot
            controller.handle(command)
            assertEquals(listOf("ni"), attempts)
            assertEquals(0, deletes)
            assertEquals(before, controller.state.snapshot)
            controller.close()
        }
    }

    @Test fun `model winner observer failure keeps conversion available`() {
        val engine = object : InputEngine by TestEngine() {
            override fun handle(key: EngineKey) = EngineUpdate(EngineSnapshot("nihao", "nihao", listOf(
                Candidate("one", "你好", input = "nihao"), Candidate("two", "拟好", input = "nihao"))))
        }
        var fail = false
        val connection = RecordingConnection()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization(),
            onStateChanged = { if (fail) error("Fixture renderer failure") })
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihao"))
        fail = true
        assertTrue(controller.applyModelWinner(controller.state.candidateRevision, 1))
        assertEquals("拟好", controller.state.snapshot.candidates.first().text)
        controller.handle(InputCommand.Text("x"))
        assertTrue(connection.commits.isEmpty())
        assertTrue(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test fun `rejected explicit language commit keeps composition and language`() {
        val connection = object : RecordingConnection() {
            override fun commitText(text: String) = false
        }
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        val before = controller.state.snapshot
        controller.switchLanguage()
        assertEquals(InputLanguage.CHINESE, controller.state.language)
        assertEquals(before, controller.state.snapshot)
        controller.close()
    }

    @Test fun `failing state observer never converts the session to literal input`() {
        val connection = RecordingConnection()
        var renders = 0
        val controller = InputSessionController(
            connection, { TestEngine() }, RecordingPersonalization(),
            // A rendering fault must stay a display fault. Recovery used to run
            // from it, committing the pre-edit and then every later key as
            // literal text for the rest of the session.
            onStateChanged = { renders += 1; if (renders > 1) error("renderer failed") },
        )
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Text("i"))
        controller.handle(InputCommand.Text("h"))
        assertEquals("nih", controller.state.snapshot.rawInput)
        assertTrue(controller.state.snapshot.isComposing)
        assertEquals(emptyList<String>(), connection.commits)
        controller.close()
    }

    @Test fun `privacy tightening before language switch never commits old input`() {
        val connection = RecordingConnection()
        val store = RecordingPersonalization()
        val controller = InputSessionController(connection, { TestEngine() }, store)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
        controller.switchLanguage()
        assertTrue(connection.commits.isEmpty())
        assertTrue(store.learned.isEmpty())
        assertFalse(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test fun `explicit language switch preserves raw input without learning`() {
        val connection = RecordingConnection()
        val store = RecordingPersonalization()
        val controller = InputSessionController(connection, { TestEngine() }, store)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.switchLanguage()
        assertEquals(listOf("ni"), connection.commits)
        assertEquals(InputLanguage.ENGLISH, controller.state.language)
        assertFalse(controller.state.snapshot.isComposing)
        assertTrue(store.learned.isEmpty())
        controller.close()
    }

    @Test fun `configuration language change preserves unfinished input without learning`() {
        val connection = RecordingConnection()
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.setLanguage(InputLanguage.ENGLISH)
        assertEquals(listOf("ni"), connection.commits)
        assertFalse(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test fun `kaomoji follows rime candidates and stale custom selection cannot commit`() {
        val connection = RecordingConnection()
        val store = RecordingPersonalization()
        var custom = true
        val engine = object : InputEngine by TestEngine() {
            override val descriptor = EngineDescriptor("rime.luna-pinyin", "Rime", "1", setOf(InputLanguage.CHINESE))
        }
        val source = KaomojiCandidateSource { input, allowed ->
            if (input != "nihao") emptyList() else listOf(KaomojiSuggestion("public:hello", "(^_^)") ) +
                if (allowed && custom) listOf(KaomojiSuggestion("custom:one", "(o_o)", true)) else emptyList()
        }
        val controller = InputSessionController(connection, { engine }, store, kaomojiCandidates = source)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihao"))
        assertEquals(listOf("你好", "(^_^)", "(o_o)"), controller.state.snapshot.candidates.map { it.text })
        val stale = controller.state.snapshot.candidates.last()
        custom = false
        controller.handle(InputCommand.SelectCandidate(2, stale.id))
        assertTrue(connection.commits.isEmpty())
        controller.handle(InputCommand.SelectCandidate(1, stale.id))
        assertTrue(connection.commits.isEmpty())
        controller.handle(InputCommand.SelectCandidate(1, controller.state.snapshot.candidates[1].id))
        assertEquals(listOf("(^_^)"), connection.commits)
        assertTrue(store.learned.isEmpty())
        controller.close()
    }

    @Test fun `privacy tightening removes personal kaomoji without retaining composition`() {
        val connection = RecordingConnection()
        val engine = object : InputEngine by TestEngine() {
            override val descriptor = EngineDescriptor("rime.luna-pinyin", "Rime", "1", setOf(InputLanguage.CHINESE))
        }
        val source = KaomojiCandidateSource { _, allowed ->
            listOf(KaomojiSuggestion("public:one", "(^_^)")) +
                if (allowed) listOf(KaomojiSuggestion("custom:one", "(o_o)", true)) else emptyList()
        }
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization(), kaomojiCandidates = source)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        assertEquals(3, controller.state.snapshot.candidates.size)
        controller.updatePrivacy(PrivacyConfiguration(incognitoMode = true))
        assertTrue(controller.state.snapshot.candidates.isEmpty())
        controller.handle(InputCommand.Text("ni"))
        assertEquals(listOf("你好", "(^_^)"), controller.state.snapshot.candidates.map { it.text })
        controller.close()
    }
    @Test fun `prediction restriction follows engine switches and clears on ordinary editor restart`() {
        val contexts = mutableListOf<EditorContext>()
        val controller = InputSessionController(RecordingConnection(), {
            object : InputEngine by TestEngine() {
                override fun start(context: EditorContext): EngineSnapshot {
                    contexts += context
                    return EngineSnapshot.Empty
                }
            }
        }, RecordingPersonalization())
        controller.start(textEditor().apply {
            inputType = inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.setLanguage(InputLanguage.ENGLISH)
        assertEquals(listOf(InputLanguage.CHINESE, InputLanguage.ENGLISH), contexts.map { it.language })
        assertTrue(contexts.none { it.predictionsAllowed || it.learningAllowed })
        controller.start(textEditor().apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING },
            InputLanguage.ENGLISH, PrivacyConfiguration())
        assertTrue(contexts.last().predictionsAllowed)
        assertFalse(contexts.last().learningAllowed)
        controller.close()
    }

    @Test fun `no suggestions editor personalizes Chinese conversion but learns only explicit selections`() {
        for (command in listOf(InputCommand.SelectCandidate(0), InputCommand.Space, InputCommand.Enter)) {
            val connection = ComposingRecordingConnection()
            val personal = RecordingPersonalization()
            val controller = controller(connection, personal)
            controller.start(textEditor().apply {
                inputType = inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }, InputLanguage.CHINESE, PrivacyConfiguration())
            "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
            assertTrue(controller.state.snapshot.candidates.any { it.text == "你好" })
            assertTrue(connection.commits.isEmpty())
            controller.handle(command)
            assertEquals(listOf(if (command == InputCommand.Enter) "nihao" else "你好"), connection.commits)
            assertFalse(controller.state.snapshot.isComposing)
            assertTrue(personal.suggestionCalls > 0)
            assertEquals(if (command is InputCommand.SelectCandidate) 1 else 0, personal.learned.size)
            assertTrue(personal.learned.all { it.allowed })
            assertTrue(personal.usedIds.isEmpty())
            assertFalse(controller.state.privacy.personalizationAllowed)
            controller.close()
        }
    }

    @Test fun `appended personal rows can be selected while space follows the highlight and enter preserves input`() {
        for (command in listOf(InputCommand.Space, InputCommand.Enter, InputCommand.SelectCandidate(0))) {
            val editor = RecordingConnection()
            val store = object : dev.zeroinput.engine.api.PagedPersonalizationStore {
                override fun suggestionPage(prefix: String, language: InputLanguage, offset: Int, limit: Int) =
                    dev.zeroinput.engine.api.PersonalSuggestionPage(
                        (offset until minOf(offset + limit, 20)).map { PersonalSuggestion("$it", "词组$it", 1) }, offset + limit < 20)
                override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = suggestionPage(prefix, language, 0, limit).items
                override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
                override fun recordUse(id: String, learningAllowed: Boolean) = Unit
            }
            val controller = InputSessionController(editor, { TestEngine() }, store)
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("ni"))
            controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            val snapshot = controller.state.snapshot
            assertEquals("你好", snapshot.candidates.first().text)
            val later = snapshot.candidates.indexOfFirst { it.text == "词组8" }
            assertTrue(later > 0)
            val expected = when (command) {
                InputCommand.Enter -> "ni"
                InputCommand.Space -> snapshot.candidates[snapshot.highlightedIndex].text
                else -> "词组8"
            }
            controller.handle(if (command is InputCommand.SelectCandidate)
                InputCommand.SelectCandidate(later, snapshot.candidates[later].id) else command)
            assertEquals(listOf(expected), editor.commits)
            controller.close()
        }
    }

    @Test
    fun `unknown editor after a normal session clears candidates and never starts another engine`() {
        val connection = ComposingRecordingConnection()
        val personal = RecordingPersonalization()
        var creations = 0
        val controller = InputSessionController(connection, { creations++; TestEngine() }, personal)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        assertTrue(controller.state.snapshot.isComposing)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_NULL }, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("x"))
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(1, creations)
        assertEquals("", connection.composing)
        assertEquals(listOf("x"), connection.commits)
        assertTrue(controller.state.snapshot.candidates.isEmpty())
        assertTrue(personal.learned.isEmpty())
        assertTrue(personal.usedIds.isEmpty())
    }

    @Test
    fun `literal digit commits composition once and never runs an editor action`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("nihao"))
        controller.handle(InputCommand.LiteralText("4"))
        assertEquals(listOf("你好", "4"), connection.commits)
        assertEquals("", connection.composing)
        assertFalse(controller.state.snapshot.isComposing)
        controller.handle(InputCommand.LiteralText("2"))
        assertEquals(listOf("你好", "4", "2"), connection.commits)
    }

    @Test
    fun `literal digit preserves raw text when an engine declines composition commit`() {
        val connection = RecordingConnection()
        val engine = UnconsumingEngine("ni")
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.LiteralText("4"))
        assertEquals(listOf("ni", "4"), connection.commits)
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `reading selection uses optional port and is rejected after privacy tightening`() {
        var readingCalls = 0
        val engine = object : InputEngine by TestEngine(), ReadingSelectionEngine {
            override fun selectReading(index: Int): EngineUpdate {
                readingCalls++
                return EngineUpdate(EngineSnapshot("ni'426", "ni hao"))
            }
        }
        val controller = InputSessionController(RecordingConnection(), { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.SelectReading(0))
        assertEquals(1, readingCalls)
        assertEquals("ni'426", controller.state.snapshot.rawInput)
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD },
            InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.SelectReading(0))
        controller.handle(InputCommand.LiteralText("4"))
        assertEquals(1, readingCalls)
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `personal candidate uses engine script and preserves its learning identity`() {
        val connection = RecordingConnection()
        val personalization = RecordingPersonalization(listOf(PersonalSuggestion("fixture", "中國", 3, "zhongguo")))
        val engine = object : InputEngine by TestEngine(), CandidateTextNormalizer {
            override fun normalizeCandidateText(text: String) = "中国"
        }
        val controller = InputSessionController(connection, { engine }, personalization)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("zhongguo"))
        assertTrue(controller.state.snapshot.candidates.first().text == "中国")
        controller.handle(InputCommand.SelectCandidate(0))
        assertTrue(connection.commits.single() == "中国")
        assertEquals(listOf("fixture"), personalization.usedIds)
    }

    @Test
    fun `declined personal and kaomoji candidates preserve composition for retry`() {
        for (personal in listOf(true, false)) {
            var accept = false
            val editor = RecordingConnection()
            val connection = object : EditorConnection by editor {
                override fun commitTextResult(text: String) = if (accept) editor.commitTextResult(text) else CommitTextResult.REJECTED
            }
            val engine = object : InputEngine by TestEngine() {
                override val descriptor = EngineDescriptor("rime.luna-pinyin", "Rime", "1", setOf(InputLanguage.CHINESE))
            }
            val store = RecordingPersonalization(
                if (personal) listOf(PersonalSuggestion("fixture", "您好", 6, "nihao")) else emptyList()
            )
            val expressions = KaomojiCandidateSource { _, _ ->
                if (personal) emptyList() else listOf(KaomojiSuggestion("public:hello", "(^_^)"))
            }
            val controller = InputSessionController(connection, { engine }, store, kaomojiCandidates = expressions)
            controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Text("nihao"))
            val before = controller.state.snapshot
            val text = if (personal) "您好" else "(^_^)"
            val index = before.candidates.indexOfFirst {
                if (personal) it.id.startsWith("personal:") else it.text == text
            }
            assertTrue(index >= 0)
            controller.handle(InputCommand.SelectCandidate(index))
            assertEquals(before, controller.state.snapshot)
            assertEquals("nihao", engine.snapshot.rawInput)
            assertTrue(store.usedIds.isEmpty())
            accept = true
            controller.handle(InputCommand.SelectCandidate(index))
            assertEquals(listOf(text), editor.commits)
            assertFalse(controller.state.snapshot.isComposing)
        }
    }

    @Test
    fun `failed personal text conversion hides the suggestion and leaves base candidates usable`() {
        val personalization = RecordingPersonalization(listOf(PersonalSuggestion("fixture", "中國", 3, "zhongguo")))
        val engine = object : InputEngine by TestEngine(), CandidateTextNormalizer {
            override fun normalizeCandidateText(text: String): String = error("Conversion unavailable")
        }
        val controller = InputSessionController(RecordingConnection(), { engine }, personalization)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("zhongguo"))
        assertTrue(controller.state.snapshot.candidates.none { it.id.startsWith("personal:") })
        assertTrue(controller.state.snapshot.candidates.isNotEmpty())
    }

    @Test
    fun `candidate paging and selection do not rewrite unchanged editor composition`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        val updates = connection.compositionUpdates
        controller.handle(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
        assertEquals(updates, connection.compositionUpdates)
        assertEquals("ni", connection.composing)
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(updates, connection.compositionUpdates)
        assertEquals("", connection.composing)
        assertEquals(listOf("你好"), connection.commits)
    }

    @Test
    fun `learns a Chinese commit under its original pinyin`() {
        val connection = RecordingConnection()
        val personalization = RecordingPersonalization()
        val controller = controller(connection, personalization)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
        controller.handle(InputCommand.SelectCandidate(0))

        assertEquals(listOf("你好"), connection.commits)
        assertEquals("nihao", personalization.learned.single().shortcut)
        assertEquals("你好", personalization.learned.single().value)
        assertTrue(personalization.learned.single().allowed)
    }

    @Test
    fun `space commits the highlighted personal shortcut before the native default`() {
        val connection = RecordingConnection()
        val store = RecordingPersonalization(listOf(PersonalSuggestion("learned", "测试", 3, "cs")))
        val controller = controller(connection, store)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("cs"))
        assertEquals("测试", controller.state.snapshot.candidates.first().text)
        assertEquals(0, controller.state.snapshot.highlightedIndex)
        controller.handle(InputCommand.Space)
        assertEquals(listOf("测试"), connection.commits)
        assertTrue(store.usedIds.isEmpty())
        controller.close()
    }

    @Test
    fun `AI draft handoff removes only unfinished composition without committing it`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("cs"))
        var draft = ""
        assertTrue(controller.handoffComposition(16) { draft = it; true })
        assertEquals("cs", draft)
        assertEquals("", connection.composing)
        assertTrue(connection.commits.isEmpty())
        assertFalse(controller.state.snapshot.isComposing)
        controller.close()
    }

    @Test
    fun `committing a candidate replaces the composing preedit`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        "nihao".forEach { controller.handle(InputCommand.Text(it.toString())) }
        controller.handle(InputCommand.Space)

        assertEquals(listOf("你好"), connection.commits)
        assertEquals("", connection.composing)
    }

    @Test
    fun `reset cancels a composing preedit without committing it`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("n"))
        controller.reset()

        assertTrue(connection.commits.isEmpty())
        assertEquals("", connection.composing)
    }

    @Test
    fun `password input bypasses engines and personalization`() {
        val connection = RecordingConnection()
        val personalization = RecordingPersonalization()
        val engine = TestEngine()
        val controller = InputSessionController(connection, { engine }, personalization)
        val passwordEditor = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

        controller.start(passwordEditor, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("s"))

        assertEquals(listOf("s"), connection.commits)
        assertEquals(0, engine.handledKeys)
        assertTrue(personalization.learned.isEmpty())
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `password session does not create an engine`() {
        var created = 0
        val connection = RecordingConnection()
        val passwordEditor = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val controller = InputSessionController(
            connection = connection,
            engineProvider = {
                created += 1
                TestEngine()
            },
            personalization = RecordingPersonalization(),
        )

        controller.start(passwordEditor, InputLanguage.CHINESE, PrivacyConfiguration())

        assertEquals(0, created)
    }

    @Test
    fun `closing a session clears candidates from the idle input view`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("n"))

        controller.close()

        assertFalse(controller.state.snapshot.isComposing)
        assertTrue(controller.state.snapshot.candidates.isEmpty())
        assertEquals("", connection.composing)
    }

    @Test
    fun `personal candidate records the exact entry and becomes the highlighted default`() {
        val connection = RecordingConnection()
        val personalization = RecordingPersonalization(
            suggestions = listOf(PersonalSuggestion("term-id", "你号", 9)),
        )
        val controller = controller(connection, personalization)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Text("i"))

        assertEquals(listOf("你号", "你好"), controller.state.snapshot.candidates.map(Candidate::text))
        assertEquals(0, controller.state.snapshot.highlightedIndex)
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(listOf("你号"), connection.commits)
        assertEquals(listOf("term-id"), personalization.usedIds)
    }

    @Test
    fun `background personalization result appears only after a later input event`() {
        val connection = ComposingRecordingConnection()
        val personalization = RecordingPersonalization()
        var stateNotifications = 0
        val controller = InputSessionController(
            connection, { TestEngine() }, personalization,
            onStateChanged = { stateNotifications++ },
        )
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Text("i"))
        assertEquals(listOf("你好"), controller.state.snapshot.candidates.map(Candidate::text))
        assertEquals("ni", connection.composing)

        personalization.suggestions = listOf(PersonalSuggestion("async-id", "你号", 9))
        val notificationsBeforeCompletion = stateNotifications
        assertEquals(notificationsBeforeCompletion, stateNotifications)
        assertEquals(listOf("你好"), controller.state.snapshot.candidates.map(Candidate::text))
        assertEquals("ni", connection.composing)

        controller.handle(InputCommand.Text("h"))
        assertTrue(stateNotifications > notificationsBeforeCompletion)
        assertTrue(controller.state.snapshot.candidates.any { it.id == "personal:async-id" })
    }

    @Test
    fun `sessions that cannot learn do not read or write personal candidates`() {
        val connection = RecordingConnection()
        val personalization = RecordingPersonalization(
            suggestions = listOf(PersonalSuggestion("private", "私词", 20)),
        )
        val controller = controller(connection, personalization)
        val emailEditor = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }

        controller.start(emailEditor, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Space)

        assertEquals(0, personalization.suggestionCalls)
        assertTrue(controller.state.snapshot.candidates.none { it.text == "私词" })
        assertTrue(personalization.learned.isEmpty())
    }

    @Test
    fun `a repeated privacy configuration is a no-op`() {
        val connection = ComposingRecordingConnection()
        val controller = controller(connection, RecordingPersonalization())
        val configuration = PrivacyConfiguration(learningEnabled = true, incognitoMode = false)
        controller.start(textEditor(), InputLanguage.CHINESE, configuration)
        controller.handle(InputCommand.Text("n"))
        assertTrue(controller.state.snapshot.isComposing)
        connection.compositionUpdates = 0

        // Same configuration: no re-evaluation, so the editor is untouched.
        assertFalse(controller.updatePrivacy(configuration))
        assertEquals(0, connection.compositionUpdates)

        // A genuinely different configuration still clears the pre-edit.
        assertTrue(controller.updatePrivacy(PrivacyConfiguration(learningEnabled = false)))
        assertTrue(connection.compositionUpdates > 0)
    }

    @Test
    fun `privacy changes invalidate an already open session`() {
        val connection = ComposingRecordingConnection()
        val personalization = RecordingPersonalization(
            suggestions = listOf(PersonalSuggestion("private", "私词", 20)),
        )
        val controller = controller(connection, personalization)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("n"))
        personalization.suggestionCalls = 0

        assertTrue(
            controller.updatePrivacy(
                PrivacyConfiguration(learningEnabled = false),
            ),
        )

        assertFalse(controller.state.privacy.personalizationAllowed)
        assertTrue(connection.commits.isEmpty())
        assertEquals("", connection.composing)
        assertEquals(0, personalization.suggestionCalls)
    }

    @Test
    fun `deferred startup uses the immediate engine without touching the pack provider`() {
        val connection = RecordingConnection()
        val immediate = PreparedTestEngine("immediate")
        var providerCalls = 0
        val controller = InputSessionController(
            connection = connection,
            engineProvider = {
                providerCalls += 1
                immediate
            },
            personalization = RecordingPersonalization(),
            languagePackProvider = { error("language-pack provider must be deferred") },
            deferHeavyEngineCreation = true,
        )

        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration(), languagePackKey = "pack@1")

        assertEquals(1, providerCalls)
        assertEquals("pack@1", controller.state.languagePackKey)
        assertTrue(immediate.started)
    }

    @Test
    fun `prepared engine is adopted only for the matching editor context`() {
        val connection = RecordingConnection()
        val immediate = PreparedTestEngine("immediate")
        val controller = InputSessionController(
            connection = connection,
            engineProvider = { immediate },
            personalization = RecordingPersonalization(),
            deferHeavyEngineCreation = true,
        )
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        val preparedEngine = PreparedTestEngine("prepared")
        val prepared = PreparedInputEngine(
            language = InputLanguage.CHINESE,
            languagePackKey = null,
            packageName = null,
            privacy = controller.state.privacy,
            snapshot = EngineSnapshot.Empty,
            engine = preparedEngine,
        )

        assertTrue(controller.adoptPreparedEngine(prepared))
        assertTrue(immediate.closed)
        assertFalse(preparedEngine.closed)

        val stale = PreparedTestEngine("stale")
        val staleResult = PreparedInputEngine(
            language = InputLanguage.CHINESE,
            languagePackKey = null,
            packageName = "other.editor",
            privacy = controller.state.privacy,
            snapshot = EngineSnapshot.Empty,
            engine = stale,
        )
        assertFalse(controller.adoptPreparedEngine(staleResult))
        assertTrue(stale.closed)

        val oldPrivacyEngine = PreparedTestEngine("old-privacy")
        val oldPrivacy = controller.state.privacy
        val oldPrivacyResult = PreparedInputEngine(
            language = InputLanguage.CHINESE,
            languagePackKey = null,
            packageName = null,
            privacy = oldPrivacy,
            snapshot = EngineSnapshot.Empty,
            engine = oldPrivacyEngine,
        )
        assertTrue(controller.updatePrivacy(PrivacyConfiguration(learningEnabled = false)))
        assertFalse(controller.adoptPreparedEngine(oldPrivacyResult))
        assertTrue(oldPrivacyEngine.closed)
    }

    @Test
    fun `prepared engine is closed when a composition is active`() {
        val controller = InputSessionController(
            connection = ComposingRecordingConnection(),
            engineProvider = { PreparedTestEngine("immediate") },
            personalization = RecordingPersonalization(),
            deferHeavyEngineCreation = true,
        )
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("n"))
        val preparedEngine = PreparedTestEngine("prepared")
        val prepared = PreparedInputEngine(
            language = InputLanguage.CHINESE,
            languagePackKey = null,
            packageName = null,
            privacy = controller.state.privacy,
            snapshot = EngineSnapshot.Empty,
            engine = preparedEngine,
        )

        assertFalse(controller.adoptPreparedEngine(prepared))
        assertTrue(preparedEngine.closed)
    }

    @Test
    fun `unconsumed character and space fall back to the editor`() {
        val connection = RecordingConnection()
        val engine = UnconsumingEngine()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("¥"))
        controller.handle(InputCommand.Space)

        assertEquals(listOf("¥", " "), connection.commits)
    }

    @Test
    fun `no enter action flag sends newline without invoking send even in a private editor`() {
        for (private in listOf(false, true)) {
            val connection = RecordingConnection()
            val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
            val info = textEditor().apply {
                imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
                if (private) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            controller.start(info, InputLanguage.CHINESE, PrivacyConfiguration())
            controller.handle(InputCommand.Enter)
            assertEquals(1, connection.enterKeys)
            assertTrue(connection.editorActions.isEmpty())
            controller.close()
        }
    }

    @Test
    fun `empty composition uses the editor search action and falls back only if declined`() {
        val connection = RecordingConnection()
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
        controller.start(textEditor().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Enter)
        assertEquals(listOf(EditorInfo.IME_ACTION_SEARCH), connection.editorActions)
        assertEquals(1, connection.enterKeys)
        controller.close()
    }

    @Test
    fun `uncertain editor action is not followed by a synthetic enter key`() {
        val recorded = RecordingConnection()
        val connection = object : EditorConnection by recorded {
            override fun performEditorActionResult(actionId: Int): CommitTextResult {
                recorded.performEditorAction(actionId)
                return CommitTextResult.UNKNOWN
            }
        }
        val controller = InputSessionController(connection, { TestEngine() }, RecordingPersonalization())
        controller.start(textEditor().apply { imeOptions = EditorInfo.IME_ACTION_SEND }, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Enter)
        assertEquals(listOf(EditorInfo.IME_ACTION_SEND), recorded.editorActions)
        assertEquals(0, recorded.enterKeys)
        controller.close()
    }

    @Test
    fun `enter commits unknown composition and only the next enter reaches the editor`() {
        val connection = RecordingConnection()
        val engine = UnconsumingEngine(composition = "qz")
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("q"))
        controller.handle(InputCommand.Text("z"))

        controller.handle(InputCommand.Enter)

        assertEquals(0, engine.enterCalls)
        assertEquals(listOf("qz"), connection.commits)
        assertEquals(0, connection.enterKeys)
        assertFalse(controller.state.snapshot.isComposing)
        controller.handle(InputCommand.Enter)
        assertEquals(1, connection.enterKeys)
    }

    @Test
    fun `a character reflected in the update snapshot is not duplicated`() {
        val connection = ComposingRecordingConnection()
        val engine = StaleSnapshotEngine()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("q"))

        assertTrue(connection.commits.isEmpty())
        assertEquals("q", connection.composing)
        assertEquals("q", controller.state.snapshot.rawInput)
    }

    @Test
    fun `unconsumed character preserves the composition from before a cleared update`() {
        val connection = ComposingRecordingConnection()
        val engine = ClearingUnconsumedEngine()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Text("¥"))

        assertEquals(listOf("n", "¥"), connection.commits)
        assertEquals("", connection.composing)
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `candidate selection uses the snapshot returned by the key event`() {
        val connection = ComposingRecordingConnection()
        val engine = StaleCandidateEngine()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("q"))
        controller.handle(InputCommand.SelectCandidate(0))

        assertEquals(listOf("候选"), connection.commits)
    }

    @Test
    fun `enter ignores a stale engine property after a completed commit`() {
        val connection = RecordingConnection()
        val engine = StaleAfterCommitEngine()
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("n"))
        controller.handle(InputCommand.Space)
        controller.handle(InputCommand.Enter)

        assertEquals(listOf("你"), connection.commits)
        assertEquals(1, connection.enterKeys)
        assertEquals(0, engine.enterCalls)
    }

    @Test
    fun `unconsumed backspace flushes a composing snapshot before editor deletion`() {
        val connection = ComposingRecordingConnection()
        val engine = UnconsumingEngine(composition = "qz")
        val controller = InputSessionController(connection, { engine }, RecordingPersonalization())
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())

        controller.handle(InputCommand.Text("q"))
        controller.handle(InputCommand.Text("z"))
        controller.handle(InputCommand.Backspace)

        assertEquals(listOf("qz"), connection.commits)
        assertEquals("", connection.composing)
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `engine start failure degrades to direct editor input`() {
        val connection = RecordingConnection()
        val controller = InputSessionController(
            connection = connection,
            engineProvider = { error("native engine unavailable") },
            personalization = RecordingPersonalization(),
        )

        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("¥"))
        controller.handle(InputCommand.Space)
        controller.handle(InputCommand.Backspace)

        assertEquals(listOf("¥", " "), connection.commits)
        assertFalse(controller.state.snapshot.isComposing)
    }

    @Test
    fun `selected language pack is retried after asynchronous discovery`() {
        val connection = RecordingConnection()
        var discovered = false
        val packEngine = TestEngine()
        val controller = InputSessionController(
            connection = connection,
            engineProvider = { TestEngine() },
            personalization = RecordingPersonalization(),
            languagePackProvider = { if (discovered) packEngine else null },
            languagePackDiscoveryComplete = { discovered },
        )

        controller.start(
            textEditor(),
            InputLanguage.CHINESE,
            PrivacyConfiguration(),
            languagePackKey = "pack@1",
        )
        assertEquals("pack@1", controller.state.languagePackKey)

        discovered = true
        assertTrue(controller.reloadLanguagePackIfIdle())
        assertEquals("pack@1", controller.state.languagePackKey)
    }

    @Test
    fun `learning write failures are counted without breaking commits`() {
        val connection = RecordingConnection()
        val store = object : PersonalizationStore {
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
                throw IllegalStateException("store unavailable")
            }
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(connection, { TestEngine() }, store)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(listOf("你好"), connection.commits)
        assertEquals(1, controller.learningFailureCount)
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(listOf("你好", "你好"), connection.commits)
        assertEquals(2, controller.learningFailureCount)
        controller.close()
    }

    @Test
    fun `recordUse failure is counted and the personal candidate still commits`() {
        val connection = RecordingConnection()
        val store = object : PersonalizationStore {
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                if (prefix.isEmpty()) emptyList() else listOf(PersonalSuggestion("fixture", "词组", 3, "ni"))
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
            override fun recordUse(id: String, learningAllowed: Boolean) {
                throw IllegalStateException("store unavailable")
            }
        }
        val controller = InputSessionController(connection, { TestEngine() }, store)
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        assertEquals("词组", controller.state.snapshot.candidates.first().text)
        controller.handle(InputCommand.SelectCandidate(0))
        assertEquals(listOf("词组"), connection.commits)
        assertEquals(1, controller.learningFailureCount)
        controller.close()
    }

    @Test
    fun `association order follows personal frequency and an accepted click writes back`() {
        val connection = RecordingConnection()
        val learned = mutableListOf<Pair<String, String>>()
        val store = object : PersonalFrequencyStore {
            override fun frequenciesFor(words: List<String>, language: InputLanguage) = mapOf("世界" to 9)
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
                learned += shortcut to value
            }
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(connection, { TestEngine() }, store,
            nextWordPredictor = NextWordPredictor { _, _, _ ->
                listOf(NextWordSuggestion("朋友"), NextWordSuggestion("世界"))
            })
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.Space)
        // The static table order 朋友→世界 is reranked by the learned frequency.
        assertEquals(listOf("世界", "朋友"), controller.state.snapshot.candidates.map { it.text })
        controller.handle(InputCommand.SelectCandidate(0, controller.state.snapshot.candidates.first().id))
        assertEquals(listOf("你好", "世界"), connection.commits)
        // The typed commit learns through apply(); the association click then
        // writes itself back.  ADR 0014 phase 1: the Chinese value itself is
        // the shortcut.
        assertEquals(listOf("世界" to "世界"), learned)
        controller.close()
    }

    @Test
    fun `association write-back failure is counted without breaking the commit`() {
        val connection = RecordingConnection()
        val store = object : PersonalizationStore {
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) {
                // Only the association write-back fails; the typed commit's own
                // learning succeeds so the counter isolates the click path.
                if (value == "朋友") throw IllegalStateException("store unavailable")
            }
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(connection, { TestEngine() }, store,
            nextWordPredictor = NextWordPredictor { _, _, _ -> listOf(NextWordSuggestion("朋友")) })
        controller.start(textEditor(), InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.Space)
        assertEquals(listOf("朋友"), controller.state.snapshot.candidates.map { it.text })
        controller.handle(InputCommand.SelectCandidate(0, controller.state.snapshot.candidates.single().id))
        assertEquals(listOf("你好", "朋友"), connection.commits)
        assertEquals(1, controller.learningFailureCount)
        controller.close()
    }

    @Test
    fun `sensitive editors never query the frequency port for associations`() {
        var lookups = 0
        val connection = RecordingConnection()
        val store = object : PersonalFrequencyStore {
            override fun frequenciesFor(words: List<String>, language: InputLanguage): Map<String, Int> {
                lookups++
                return emptyMap()
            }
            override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) =
                emptyList<PersonalSuggestion>()
            override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) = Unit
            override fun recordUse(id: String, learningAllowed: Boolean) = Unit
        }
        val controller = InputSessionController(connection, { TestEngine() }, store,
            nextWordPredictor = NextWordPredictor { _, _, _ -> listOf(NextWordSuggestion("朋友")) })
        controller.start(EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }, InputLanguage.CHINESE, PrivacyConfiguration())
        controller.handle(InputCommand.Text("ni"))
        controller.handle(InputCommand.LiteralText("x"))
        assertEquals(0, lookups)
        controller.close()
    }

    private fun controller(
        connection: EditorConnection,
        personalization: RecordingPersonalization,
    ) = InputSessionController(connection, { TestEngine() }, personalization)

    private fun textEditor() = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }

    private data class LearningCall(
        val shortcut: String,
        val value: String,
        val allowed: Boolean,
    )

    private class RecordingPersonalization(
        var suggestions: List<PersonalSuggestion> = emptyList(),
    ) : PersonalizationStore {
        val learned = mutableListOf<LearningCall>()
        val usedIds = mutableListOf<String>()
        var suggestionCalls = 0

        override fun suggestionsFor(
            prefix: String,
            language: InputLanguage,
            limit: Int,
        ): List<PersonalSuggestion> {
            suggestionCalls += 1
            return if (prefix.isEmpty()) emptyList() else suggestions.take(limit)
        }

        override fun learn(
            shortcut: String,
            value: String,
            language: InputLanguage,
            learningAllowed: Boolean,
        ) {
            learned += LearningCall(shortcut, value, learningAllowed)
        }

        override fun recordUse(id: String, learningAllowed: Boolean) {
            if (learningAllowed) usedIds += id
        }
    }

    private open class RecordingConnection : EditorConnection {
        val commits = mutableListOf<String>()
        val editorActions = mutableListOf<Int>()
        var enterKeys = 0

        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean {
            commits += text
            return true
        }
        override fun deleteBeforeCursor() = Unit
        override fun performEditorAction(actionId: Int): Boolean { editorActions += actionId; return false }
        override fun sendEnterKey() {
            enterKeys += 1
        }
    }

    private class PreparedTestEngine(
        private val id: String,
    ) : InputEngine {
        private var current = EngineSnapshot.Empty
        var started = false
        var closed = false

        override val descriptor = EngineDescriptor(
            id = id,
            displayName = id,
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )

        override val snapshot: EngineSnapshot
            get() = current

        override fun start(context: EditorContext): EngineSnapshot {
            started = true
            current = EngineSnapshot.Empty
            return current
        }

        override fun handle(key: EngineKey): EngineUpdate = when (key) {
            is EngineKey.Character -> {
                current = EngineSnapshot(key.text, key.text)
                EngineUpdate(current)
            }
            else -> EngineUpdate(current, consumed = false)
        }

        override fun selectCandidate(index: Int) = EngineUpdate(current, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() {
            closed = true
            current = EngineSnapshot.Empty
        }
    }

    /** Models Android's composing span so candidate replacement regressions are visible. */
    private class ComposingRecordingConnection : EditorConnection {
        val commits = mutableListOf<String>()
        var composing = ""
        var enterKeys = 0
        var compositionUpdates = 0

        override fun setComposingText(text: String) {
            compositionUpdates++
            composing = text
        }

        override fun finishComposingText() {
            if (composing.isNotEmpty()) commits += composing
            composing = ""
        }

        override fun commitText(text: String): Boolean {
            composing = ""
            if (text.isNotEmpty()) commits += text
            return true
        }

        override fun deleteBeforeCursor() = Unit

        override fun performEditorAction(actionId: Int): Boolean = false

        override fun sendEnterKey() {
            enterKeys += 1
        }
    }

    private class TestEngine : InputEngine {
        private var rawInput = ""
        private var current = EngineSnapshot.Empty
        var handledKeys = 0
            private set
        var enterCalls = 0

        override val descriptor = EngineDescriptor(
            id = "test",
            displayName = "Test",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )
        override val snapshot: EngineSnapshot
            get() = current

        override fun start(context: EditorContext): EngineSnapshot = reset()

        override fun handle(key: EngineKey): EngineUpdate {
            handledKeys += 1
            if (key == EngineKey.Enter) enterCalls += 1
            return when (key) {
                is EngineKey.Character -> compose(rawInput + key.text)
                EngineKey.Backspace -> compose(rawInput.dropLast(1))
                EngineKey.Space,
                EngineKey.Enter,
                -> commitBest()
            }
        }

        override fun selectCandidate(index: Int): EngineUpdate =
            if (index == 0 && current.candidates.isNotEmpty()) commitBest() else EngineUpdate(current, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            rawInput = ""
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() = Unit

        private fun compose(value: String): EngineUpdate {
            rawInput = value
            current = if (value.isEmpty()) {
                EngineSnapshot.Empty
            } else {
                EngineSnapshot(value, value, listOf(Candidate("engine:0", "你好")))
            }
            return EngineUpdate(current)
        }

        private fun commitBest(): EngineUpdate {
            val committed = if (rawInput.isEmpty()) "" else "你好"
            reset()
            return EngineUpdate(current, committedText = committed, consumed = committed.isNotEmpty())
        }
    }

    private class UnconsumingEngine(
        private val composition: String = "",
    ) : InputEngine {
        private var current = EngineSnapshot.Empty
        private var raw = ""
        var enterCalls = 0

        override val descriptor = EngineDescriptor(
            id = "unconsuming",
            displayName = "Unconsuming",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )
        override val snapshot: EngineSnapshot
            get() = current

        override fun start(context: EditorContext): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun handle(key: EngineKey): EngineUpdate {
            if (key == EngineKey.Enter) enterCalls += 1
            return when (key) {
                is EngineKey.Character -> if (composition.isNotEmpty()) {
                    raw += key.text
                    current = EngineSnapshot(raw, raw)
                    EngineUpdate(current)
                } else {
                    EngineUpdate(current, consumed = false)
                }
                EngineKey.Space -> EngineUpdate(current, consumed = false)
                EngineKey.Enter -> EngineUpdate(current, consumed = false)
                EngineKey.Backspace -> EngineUpdate(current, consumed = false)
            }
        }

        override fun selectCandidate(index: Int) = EngineUpdate(current, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            raw = ""
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() {
            reset()
        }
    }

    private class StaleSnapshotEngine : InputEngine {
        private var current = EngineSnapshot.Empty

        override val descriptor = EngineDescriptor(
            id = "stale",
            displayName = "Stale",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )

        override val snapshot: EngineSnapshot
            get() = EngineSnapshot.Empty

        override fun start(context: EditorContext): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun handle(key: EngineKey): EngineUpdate =
            if (key is EngineKey.Character) {
                current = EngineSnapshot(key.text, key.text)
                EngineUpdate(current, consumed = false)
            } else {
                EngineUpdate(current, consumed = false)
            }

        override fun selectCandidate(index: Int) = EngineUpdate(current, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() {
            reset()
        }
    }

    private class ClearingUnconsumedEngine(private val clear: Boolean = true) : InputEngine {
        private var current = EngineSnapshot.Empty

        override val descriptor = EngineDescriptor(
            id = "clearing-unconsumed",
            displayName = "Clearing unconsumed",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )

        override val snapshot: EngineSnapshot
            get() = current

        override fun start(context: EditorContext): EngineSnapshot = reset()

        override fun handle(key: EngineKey): EngineUpdate {
            return if (key !is EngineKey.Character || key.text == "¥") {
                if (clear) current = EngineSnapshot.Empty
                EngineUpdate(current, consumed = false)
            } else {
                val input = current.rawInput + key.text
                current = EngineSnapshot(input, input)
                EngineUpdate(current)
            }
        }

        override fun selectCandidate(index: Int) = EngineUpdate(current, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() {
            reset()
        }
    }

    private class StaleAfterCommitEngine : InputEngine {
        private var stale = EngineSnapshot.Empty
        var enterCalls = 0

        override val descriptor = EngineDescriptor(
            id = "stale-after-commit",
            displayName = "Stale after commit",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )

        override val snapshot: EngineSnapshot
            get() = stale

        override fun start(context: EditorContext): EngineSnapshot {
            stale = EngineSnapshot.Empty
            return stale
        }

        override fun handle(key: EngineKey): EngineUpdate = when (key) {
            is EngineKey.Character -> {
                stale = EngineSnapshot(key.text, key.text)
                EngineUpdate(stale)
            }
            EngineKey.Space -> EngineUpdate(EngineSnapshot.Empty, committedText = "你")
            EngineKey.Enter -> {
                enterCalls += 1
                EngineUpdate(stale, consumed = false)
            }
            EngineKey.Backspace -> EngineUpdate(stale, consumed = false)
        }

        override fun selectCandidate(index: Int) = EngineUpdate(stale, consumed = false)

        override fun changePage(direction: PageDirection) = EngineUpdate(stale, consumed = false)

        override fun reset(): EngineSnapshot {
            stale = EngineSnapshot.Empty
            return stale
        }

        override fun close() = Unit
    }

    /** Exposes an empty property snapshot while returning a fresh update. */
    private class StaleCandidateEngine : InputEngine {
        private var current = EngineSnapshot.Empty

        override val descriptor = EngineDescriptor(
            id = "stale-candidate",
            displayName = "Stale candidate",
            version = "1",
            languages = setOf(InputLanguage.CHINESE),
        )

        override val snapshot: EngineSnapshot
            get() = EngineSnapshot.Empty

        override fun start(context: EditorContext): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun handle(key: EngineKey): EngineUpdate {
            current = EngineSnapshot(
                rawInput = "q",
                composition = "q",
                candidates = listOf(Candidate("fresh:0", "候选")),
            )
            return EngineUpdate(current)
        }

        override fun selectCandidate(index: Int): EngineUpdate {
            current = EngineSnapshot.Empty
            return EngineUpdate(current, committedText = "候选")
        }

        override fun changePage(direction: PageDirection) = EngineUpdate(current, consumed = false)

        override fun reset(): EngineSnapshot {
            current = EngineSnapshot.Empty
            return current
        }

        override fun close() {
            current = EngineSnapshot.Empty
        }
    }
}
