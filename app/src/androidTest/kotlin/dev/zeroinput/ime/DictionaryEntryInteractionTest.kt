package dev.zeroinput.ime

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch
import dev.zeroinput.engine.dictionary.importer.RimeTextDictionaryParser
import dev.zeroinput.ime.dictionaries.DictionaryEntryActivity
import dev.zeroinput.ime.dictionaries.DictionaryManagerActivity
import dev.zeroinput.userdata.DictionaryEdit
import dev.zeroinput.userdata.DictionaryWord
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

@SdkSuppress(minSdkVersion = 29)
class DictionaryEntryInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val graph get() = (context.applicationContext as ZeroInputApplication).graph
    private val id = "management_interaction_fixture"

    @Test fun entryAndRenameFormsRejectOversizedEditsUntilTheAffectedFieldIsCorrected() {
        check(graph.publicDictionaries.list().none { it.id == id })
        check(id !in graph.dictionaryEdits.read().names && localEntries().isEmpty())
        graph.publicDictionaries.install(id, "Limit fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        var manager: DictionaryManagerActivity? = null
        var editor: DictionaryEntryActivity? = null
        try {
            manager = instrumentation.startActivitySync(Intent(context, DictionaryManagerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryManagerActivity
            clickText("Limit fixture")
            clickLabel(R.string.dictionary_rename)
            val title = "名".repeat(160)
            verifyRejectedEditAndCorrect(R.string.dictionary_name, title)
            clickLabel(R.string.save)
            waitFor { visibleText(title) && renameField() == null }
            assertEquals(title, graph.dictionaryEdits.read().names[id])

            editor = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
                .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
            clickText("公开原词")
            val word = "词".repeat(256)
            val reading = "ci ".repeat(340) + "yuan"
            verifyRejectedEditAndCorrect(R.string.dictionary_word, word)
            verifyRejectedEditAndCorrect(R.string.dictionary_reading, reading)
            assertTrue(localEntries().isEmpty())
            clickLabel(R.string.save)
            waitFor { visibleText(word) && !hasEditor() }
            assertEquals(DictionaryWord(word, reading, 42), localEntries().single().replacement)
        } finally {
            instrumentation.runOnMainSync { editor?.finish(); manager?.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    private fun verifyRejectedEditAndCorrect(hint: Int, full: String) {
        fun field() = visibleViews().filterIsInstance<EditText>().single { it.hint == context.getString(hint) }
        instrumentation.runOnMainSync {
            val field = field()
            val original = field.text.toString()
            field.setText(full + "x")
            assertTrue(field.text.toString() == original)
            assertNotNull(field.error)
            field.setText(full)
            assertTrue(field.text.toString() == full)
            assertNull(field.error)
            field.text.replace(full.lastIndex, full.length, "xy")
            assertTrue(field.text.toString() == full)
            assertNotNull(field.error)
        }
        clickLabel(R.string.save)
        instrumentation.runOnMainSync {
            val field = field()
            assertTrue(field.isFocused && field.isEnabled && field.error != null)
            field.text.replace(full.lastIndex, full.length, full.takeLast(1))
            assertNull(field.error)
        }
    }

    @Test fun restoringABundledTableReenablesItAndClearsBothNameAndEntries() {
        val bundled = graph.builtInDictionaries
        val edits = graph.dictionaryEdits
        val original = bundled.list().single { it.table == "jichu" }
        check(original.enabled && original.replacement == null)
        check(edits.read().let { state -> original.id !in state.names && state.entries.none { it.dictionaryId == original.id } })
        var manager: DictionaryManagerActivity? = null
        try {
            bundled.setEnabled(original.table, false)
            edits.rename(original.id, "Restore fixture")
            edits.save(DictionaryEdit(original.id, null, DictionaryWord("词", "ci", 1)))
            manager = instrumentation.startActivitySync(Intent(context, DictionaryManagerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryManagerActivity
            clickText("Restore fixture")
            clickLabel(R.string.dictionary_restore_original)
            clickLabel(android.R.string.ok)
            waitFor { visibleText(context.getString(R.string.public_dictionary_pending)) && !visibleText("Restore fixture") }
            assertTrue(bundled.list().single { it.id == original.id }.enabled)
            assertTrue(edits.read().let { state ->
                original.id !in state.names && state.entries.none { it.dictionaryId == original.id }
            })
        } finally {
            instrumentation.runOnMainSync { manager?.finish() }
            instrumentation.waitForIdleSync()
            edits.reset(original.id)
            bundled.restore(original.table)
        }
    }

    @Test fun invalidEntryFocusesTheFirstIncorrectFieldAndEditingClearsItsError() {
        check(graph.publicDictionaries.list().none { it.id == id })
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        try {
            clickText("公开原词")
            fun field(hint: Int) = visibleViews().filterIsInstance<EditText>().single { it.hint == context.getString(hint) }
            fun expectError(hint: Int, correction: String) {
                clickLabel(R.string.save)
                instrumentation.runOnMainSync {
                    val failed = field(hint)
                    assertTrue(failed.isFocused && !failed.error.isNullOrEmpty())
                    assertEquals(1, visibleViews().filterIsInstance<EditText>().count { it.error != null })
                    failed.setText(correction)
                    assertNull(failed.error)
                }
            }
            fill(R.string.dictionary_word, " ")
            fill(R.string.dictionary_reading, "")
            expectError(R.string.dictionary_word, "公开原词")
            expectError(R.string.dictionary_reading, "invalid!")
            expectError(R.string.dictionary_reading, "gong kai yuan ci")
            fill(R.string.dictionary_weight, "2147483648")
            expectError(R.string.dictionary_weight, "1")
            assertTrue(localEntries().isEmpty())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.publicDictionaries.remove(id)
        }
    }

    @Test fun changingTheQueryBeforePagingStartsAtTheFirstMatch() {
        check(graph.publicDictionaries.list().none { it.id == id })
        val source = "---\nname: fixture\n...\n👩‍💻\tma\t1\n" + (1..50).joinToString("") { "word$it\tci\t1\n" }
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture", source.byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        try {
            clickLabel(R.string.dictionary_next)
            waitFor { visibleText("word49") }
            clickLabel(R.string.dictionary_previous)
            waitFor { visibleText(context.getString(R.string.dictionary_next)) }
            fill(R.string.dictionary_search_hint, "word49")
            clickLabel(R.string.dictionary_next)
            waitFor { visibleText("word49") && !visibleText(context.getString(R.string.dictionary_previous)) }
            clickLabel(R.string.dictionary_changes_only)
            waitFor { visibleText(context.getString(R.string.dictionary_no_entries)) }
            clickLabel(R.string.dictionary_changes_only)
            waitFor { visibleText("word49") }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.publicDictionaries.remove(id)
        }
    }

    @Test fun addEditDeleteAndUndoArePersistedThroughTheEntryPage() {
        check(graph.publicDictionaries.list().none { it.id == id })
        check(graph.dictionaryEdits.read().entries.none { it.dictionaryId == id })
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        try {
            waitFor { visibleText("公开原词") }
            instrumentation.runOnMainSync {
                val toolbar = views(activity.window.decorView).filterIsInstance<MaterialToolbar>().single()
                toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0)
            }
            fill(R.string.dictionary_word, "公开新增词")
            fill(R.string.dictionary_reading, "gong kai xin zeng ci")
            fill(R.string.dictionary_weight, "99")
            clickLabel(R.string.save)
            waitFor { visibleText("公开新增词") && !hasEditor() }
            assertEquals(99, localEntries().single().replacement?.weight)

            clickText("公开新增词")
            fill(R.string.dictionary_word, "公开修改词")
            fill(R.string.dictionary_weight, "100")
            clickLabel(R.string.save)
            waitFor { visibleText("公开修改词") && !hasEditor() }
            assertEquals("公开修改词", localEntries().single().replacement?.text)
            assertEquals(100, localEntries().single().replacement?.weight)

            clickText("公开修改词")
            clickLabel(R.string.delete)
            instrumentation.runOnMainSync {
                fun confirmButton(label: Int) = visibleViews().filterIsInstance<TextView>().single {
                    it.isClickable && it.text.toString() == context.getString(label)
                }
                val delete = confirmButton(R.string.delete)
                val cancel = confirmButton(android.R.string.cancel)
                delete.performClick()
                assertFalse(delete.isEnabled || cancel.isEnabled)
            }
            waitFor { !visibleText("公开修改词") && visibleText("公开原词") }
            assertTrue(localEntries().isEmpty())

            clickText("公开原词")
            clickLabel(R.string.delete)
            clickLabel(R.string.delete)
            waitFor { visibleText(context.getString(R.string.dictionary_deleted_entry, "公开原词", "gong kai yuan ci", 42)) }
            assertNull(localEntries().single().replacement)
            instrumentation.runOnMainSync {
                views(activity.window.decorView).filterIsInstance<MaterialSwitch>().single().isChecked = true
            }
            waitFor { visibleText(context.getString(R.string.dictionary_deleted_entry, "公开原词", "gong kai yuan ci", 42)) }
            clickText(context.getString(R.string.dictionary_deleted_entry, "公开原词", "gong kai yuan ci", 42))
            clickLabel(R.string.dictionary_undo_entry)
            waitFor { visibleText(context.getString(R.string.dictionary_no_entries)) && !hasEditor() }
            assertTrue(localEntries().isEmpty())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    private fun localEntries() = graph.dictionaryEdits.read().entries.filter { it.dictionaryId == id }

    @Test fun undoOnTheLastPageReturnsToVisibleMatchesAndFreezesCompetingActions() {
        check(graph.publicDictionaries.list().none { it.id == id })
        check(localEntries().isEmpty())
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        var activity: DictionaryEntryActivity? = null
        try {
            for (index in 1..81) graph.dictionaryEdits.save(DictionaryEdit(id, null, DictionaryWord("row-$index", "ci", 1)))
            activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
                .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
            waitFor { visibleText("row-1\n") }
            clickLabel(R.string.dictionary_changes_only)
            for (last in listOf(81, 41)) {
                repeat(last / 40) { clickLabel(R.string.dictionary_next) }
                clickText("row-$last\n")
                clickAndCheckLocked(R.string.dictionary_undo_entry)
                waitFor { visibleText("row-1\n") && visibleText("row-40\n") && !hasEditor() }
                assertEquals(last - 1, localEntries().size)
                if (last == 81) localEntries().drop(41).forEach { graph.dictionaryEdits.undo(it) }
            }
            instrumentation.runOnMainSync {
                assertFalse(visibleText(context.getString(R.string.dictionary_next)))
                assertFalse(visibleText(context.getString(R.string.dictionary_previous)))
            }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    private fun clickAndCheckLocked(label: Int) {
        // The worker cannot deliver to the main queue until this interaction returns.
        instrumentation.runOnMainSync {
            fun button(resource: Int) = visibleViews().filterIsInstance<TextView>().last {
                it.text.toString() == context.getString(resource) && it.isClickable
            }
            val fields = visibleViews().filterIsInstance<EditText>().filter {
                it.hint != context.getString(R.string.dictionary_search_hint)
            }
            val actions = listOf(R.string.save, R.string.delete, android.R.string.cancel).map(::button)
            val clicked = button(label)
            clicked.performClick()
            assertEquals(3, fields.size)
            assertTrue((fields + actions + clicked).none { it.isEnabled })
        }
    }

    @Test fun staleDictionaryNameCannotOverwriteANewerRenameAndReloadAllowsRetry() {
        check(graph.publicDictionaries.list().none { it.id == id })
        check(id !in graph.dictionaryEdits.read().names && localEntries().isEmpty())
        graph.publicDictionaries.install(id, "Title fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryManagerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryManagerActivity
        try {
            clickText("Title fixture")
            clickLabel(R.string.dictionary_rename)
            fill(R.string.dictionary_name, "  ")
            clickLabel(R.string.save)
            instrumentation.runOnMainSync {
                val field = visibleViews().filterIsInstance<EditText>().single { it.hint == context.getString(R.string.dictionary_name) }
                assertTrue(field.isFocused)
                assertEquals(context.getString(R.string.dictionary_name_required), field.error.toString())
                assertEquals("  ", field.text.toString())
            }
            val invalid = "工作👩‍💻"
            fill(R.string.dictionary_name, invalid)
            clickLabel(R.string.save)
            instrumentation.runOnMainSync {
                val field = checkNotNull(renameField())
                assertTrue(field.isEnabled && field.isFocused && field.text.toString() == invalid)
                assertEquals(context.getString(R.string.dictionary_name_invalid), field.error.toString())
            }
            fill(R.string.dictionary_name, "Old form")
            graph.dictionaryEdits.rename(id, "New title")
            clickLabel(R.string.save)
            waitFor { renameField()?.error?.toString() == context.getString(R.string.dictionary_name_changed) }
            instrumentation.runOnMainSync {
                val field = checkNotNull(renameField())
                assertTrue(field.isEnabled && field.text.toString() == "Old form")
            }
            assertTrue(graph.dictionaryEdits.read().names[id] == "New title")
            clickLabel(android.R.string.cancel)
            clickLabel(R.string.public_dictionary_home)
            clickText("New title")
            clickLabel(R.string.dictionary_rename)
            fill(R.string.dictionary_name, "Updated title")
            clickLabel(R.string.save)
            waitFor { visibleText("Updated title") && renameField() == null }
            assertTrue(graph.dictionaryEdits.read().names[id] == "Updated title")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    @Test fun stalePublicRowCannotReplaceANewerWeightAndReloadAllowsEditingIt() {
        check(graph.publicDictionaries.list().none { it.id == id })
        check(localEntries().isEmpty())
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        try {
            clickText("公开原词")
            fill(R.string.dictionary_weight, "55")
            val original = DictionaryWord("公开原词", "gong kai yuan ci", 42)
            graph.dictionaryEdits.save(DictionaryEdit(id, original, original.copy(weight = 87)))
            clickAndCheckLocked(R.string.save)
            waitFor { visibleText(context.getString(R.string.management_operation_failed)) || !hasEditor() }
            instrumentation.runOnMainSync {
                val field = visibleViews().filterIsInstance<EditText>().single { it.hint == context.getString(R.string.dictionary_weight) }
                assertTrue(field.isEnabled)
                assertEquals("55", field.text.toString())
            }
            assertEquals(87, localEntries().single().replacement?.weight)
            clickLabel(android.R.string.cancel)
            clickLabel(R.string.dictionary_search)
            clickText("公开原词")
            fill(R.string.dictionary_weight, "88")
            clickLabel(R.string.save)
            waitFor { visibleText("公开原词") && !hasEditor() }
            assertEquals(88, localEntries().single().replacement?.weight)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    @Test fun resetRejectsAnOpenFormEvenBeforeItsUiRevocationIsDelivered() {
        check(graph.publicDictionaries.list().none { it.id == id })
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        val published = graph.dictionaryEdits.onPublished
        try {
            waitFor { visibleText("公开原词") }
            clickText("公开原词")
            fill(R.string.dictionary_word, "公开修改词")
            // Model a delayed UI notification; persistence must enforce revocation itself.
            graph.dictionaryEdits.onPublished = {}
            graph.dictionaryEdits.reset(id)
            clickLabel(R.string.save)
            waitFor {
                visibleText(context.getString(R.string.management_operation_failed)) || !hasEditor()
            }
            assertTrue("An old form must not recreate reset edits", localEntries().isEmpty())
            if (visibleEditor()) clickLabel(android.R.string.cancel)
            clickLabel(R.string.dictionary_search)
            clickText("公开原词")
            fill(R.string.dictionary_weight, "57")
            clickLabel(R.string.save)
            waitFor { visibleText("公开原词") && !hasEditor() }
            assertEquals(57, localEntries().single().replacement?.weight)
        } finally {
            graph.dictionaryEdits.onPublished = published
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    @Test fun cancelledResetAfterClaimDismissesStaleDraftAndAllowsFreshEditsWithoutReopening() {
        check(graph.publicDictionaries.list().none { it.id == id } && localEntries().isEmpty())
        graph.publicDictionaries.install(id, "Fixture", "ICE", "fixture",
            "---\nname: fixture\n...\n公开原词\tgong kai yuan ci\t42\n".byteInputStream(), RimeTextDictionaryParser())
        val activity = instrumentation.startActivitySync(Intent(context, DictionaryEntryActivity::class.java)
            .putExtra(DictionaryEntryActivity.EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as DictionaryEntryActivity
        try {
            clickText("公开原词")
            fill(R.string.dictionary_weight, "98")
            val edits = graph.dictionaryEdits
            val before = edits.generation()
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                edits.reset(id) { edits.generation() == before }
            }
            waitFor { visibleText("公开原词") && !hasEditor() }
            assertTrue(localEntries().isEmpty())
            clickText("公开原词")
            fill(R.string.dictionary_weight, "67")
            clickLabel(R.string.save)
            waitFor { visibleText("公开原词") && !hasEditor() }
            assertEquals(67, localEntries().single().replacement?.weight)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            graph.dictionaryEdits.reset(id)
            graph.publicDictionaries.remove(id)
        }
    }

    private fun visibleEditor(): Boolean {
        var visible = false
        instrumentation.runOnMainSync { visible = hasEditor() }
        return visible
    }

    private fun renameField() = visibleViews().filterIsInstance<EditText>().singleOrNull {
        it.hint == context.getString(R.string.dictionary_name)
    }

    private fun fill(hint: Int, value: String) {
        instrumentation.runOnMainSync {
            visibleViews().filterIsInstance<EditText>().single { it.hint == context.getString(hint) }.setText(value)
        }
    }

    private fun clickLabel(label: Int) = clickText(context.getString(label), exact = true)

    private fun clickText(text: String, exact: Boolean = false) {
        waitFor { visibleViews().filterIsInstance<TextView>().any {
            it.isClickable && if (exact) it.text.toString() == text else it.text.startsWith(text)
        } }
        instrumentation.runOnMainSync {
            visibleViews().filterIsInstance<TextView>().last {
                it.isClickable && if (exact) it.text.toString() == text else it.text.startsWith(text)
            }.performClick()
        }
        instrumentation.waitForIdleSync()
    }

    private fun hasEditor() = visibleViews().filterIsInstance<EditText>().any { it.hint == context.getString(R.string.dictionary_word) }
    private fun visibleText(text: String) = visibleViews().filterIsInstance<TextView>().any { it.text.startsWith(text) }
    private fun visibleViews() = WindowInspector.getGlobalWindowViews().flatMap(::views).filter { it.isShown }
    private fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            var complete = false
            instrumentation.runOnMainSync { complete = condition() }
            if (complete) return
            Thread.sleep(50)
        }
        fail("Dictionary interaction did not complete")
    }
}
