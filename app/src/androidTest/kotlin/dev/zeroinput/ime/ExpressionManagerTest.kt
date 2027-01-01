package dev.zeroinput.ime

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.expressions.ExpressionManagerActivity
import dev.zeroinput.ime.testing.ExpressionManagerFixtureActivity
import dev.zeroinput.ime.testing.PickerDocumentFixture
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class ExpressionManagerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val repository get() = ExpressionManagerFixtureActivity.fixtureRepository
    private val graph get() = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph

    @Test fun exportConfirmationCannotFollowAClearIntoTheReplacementLibrary() {
        val opens = AtomicInteger()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
                opens.incrementAndGet()
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        repository.clear()
        repository.save(null, "(first)", "First", "", "happy")
        val activity = launch()
        instrumentation.addMonitor(monitor)
        try {
            val label = activity.getString(R.string.expression_export)
            fun confirm(change: () -> Unit) {
                await { roots().filterIsInstance<com.google.android.material.appbar.MaterialToolbar>()
                    .singleOrNull()?.menu?.getItem(0)?.isEnabled == true }
                onMain {
                    val menu = roots().filterIsInstance<com.google.android.material.appbar.MaterialToolbar>().single().menu
                    val export = (0 until menu.size()).map(menu::getItem).single { it.title == label }
                    assertTrue(menu.performIdentifierAction(export.itemId, 0))
                }
                instrumentation.waitForIdleSync()
                change()
                onMain { assertTrue(roots().single { it.id == android.R.id.button1 }.performClick()) }
                instrumentation.waitForIdleSync()
            }
            confirm {
                repository.clear()
                repository.save(null, "(second)", "Second", "", "happy")
            }
            assertEquals(0, opens.get())
            await { roots().filterIsInstance<TextView>().any { it.text == "(second)" } }
            confirm {}
            assertEquals(1, opens.get())
        } finally {
            instrumentation.removeMonitor(monitor)
            onMain { activity.finish() }
            repository.clear()
        }
    }

    @Test fun confirmedPickerResultImportsAnEncryptedFixtureOnce() {
        val source = PickerDocumentFixture(instrumentation.targetContext.contentResolver, "zexp")
        val opens = AtomicInteger()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_OPEN_DOCUMENT) return null
                opens.incrementAndGet()
                return Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(source.uri))
            }
        }
        var activity: ExpressionManagerActivity? = null
        instrumentation.addMonitor(monitor)
        try {
            repository.clear()
            val item = repository.save(null, "(public-import)", "Public fixture", "", "happy")
            val bytes = repository.exportEncrypted()
            try { source.writeBytes(bytes) } finally { bytes.fill(0) }
            repository.remove(item)
            activity = launch()
            fun menu() = roots().filterIsInstance<com.google.android.material.appbar.MaterialToolbar>().singleOrNull()?.menu
            fun importItem(menu: android.view.Menu) = (0 until menu.size()).map(menu::getItem).single {
                it.title == activity.getString(R.string.expression_import)
            }
            await { menu()?.let { importItem(it).isEnabled } == true }
            onMain {
                val actions = checkNotNull(menu())
                assertTrue(actions.performIdentifierAction(importItem(actions).itemId, 0))
            }
            await { roots().filterIsInstance<TextView>().any { it.text.toString() == item.value } }
            assertEquals(1, opens.get())
            assertTrue(repository.read().custom.single().value == item.value)
        } finally {
            instrumentation.removeMonitor(monitor)
            activity?.let { onMain { it.finish() } }
            source.close()
            repository.clear()
        }
    }

    @Test fun customEditorCreatesEditsAndDeletesOnlyItsPublicFixture() {
        val suffix = UUID.randomUUID().toString().take(8)
        val text = "(fixture-$suffix)"
        var activity: ExpressionManagerActivity? = null
        val changes = AtomicInteger()
        val observer = graph.observeExpressions { changes.incrementAndGet() }
        try {
            repository.clear()
            activity = launch()
            val firstActivity = activity
            await { roots().any { it.isEnabled && it.contentDescription?.toString() == firstActivity.getString(R.string.expression_add_custom) } }
            onMain {
                roots().first { it.contentDescription?.toString() == firstActivity.getString(R.string.expression_add_custom) }.performClick()
            }
            await { roots().filterIsInstance<EditText>().size == 3 }
            onMain {
                val fields = roots().filterIsInstance<EditText>()
                fields[0].setText(text)
                fields[1].setText("Public fixture")
                fields[2].setText("hello fixture")
                button(firstActivity.getString(R.string.save)).performClick()
            }
            await { roots().filterIsInstance<EditText>().isEmpty() && roots().filterIsInstance<TextView>().any { it.text.toString() == text } }
            val saved = repository.read().custom.single { it.value == text }
            assertEquals(1, changes.get())
            assertEquals("hello fixture", saved.keywords)
            onMain { firstActivity.finish() }
            activity = launch(saved.id)
            await { roots().filterIsInstance<EditText>().size == 3 }
            onMain {
                val fields = roots().filterIsInstance<EditText>()
                assertEquals(text, fields[0].text.toString())
                fields[0].setText("$text!")
                button(activity.getString(R.string.save)).performClick()
            }
            await { roots().filterIsInstance<EditText>().isEmpty() && roots().filterIsInstance<TextView>().any { it.text.toString() == "$text!" } }
            assertEquals(2, changes.get())
            onMain {
                val value = roots().filterIsInstance<TextView>().first { it.text.toString() == "$text!" }
                val row = value.parent.parent as ViewGroup
                val label = activity.getString(R.string.expression_delete_named, saved.name, "$text!")
                descendants(row).single { it.contentDescription == label }.performClick()
                button(activity.getString(R.string.delete)).performClick()
            }
            await { roots().filterIsInstance<TextView>().none { it.text.toString() == "$text!" } }
            assertTrue(repository.read().custom.none { it.id == saved.id })
            assertEquals(3, changes.get())
        } finally {
            observer.close()
            activity?.let { onMain { it.finish() } }
            repository.clear()
        }
    }

    @Test fun staleEditKeepsDraftAndNewerFavorite() = verifyConflict(edit = true)

    @Test fun staleDeleteKeepsNewerFavorite() = verifyConflict(edit = false)

    @Test fun favoriteAndUnrelatedEditNotificationsKeepTheOpenDraftSavable() {
        repository.clear()
        val original = repository.save(null, "(public-original)", "Original", "", "happy")
        val activity = launch(original.id)
        try {
            await { roots().filterIsInstance<EditText>().size == 3 && dev.zeroinput.ime.ui.EmojiCatalog.isReady }
            val draft = "(public-changed)"
            onMain { roots().filterIsInstance<EditText>().first().setText(draft) }
            repository.favorite(original.value, true)
            graph.notifyExpressionsChanged()
            repository.save(null, "(public-other)", "Other", "", "happy")
            graph.notifyExpressionsChanged()
            instrumentation.waitForIdleSync()
            onMain {
                assertTrue(roots().filterIsInstance<EditText>().first().text.toString() == draft)
                assertTrue(button(activity.getString(R.string.save)).performClick())
            }
            await { roots().filterIsInstance<EditText>().isEmpty() && roots().filterIsInstance<TextView>().any { it.text == draft } }
            val result = repository.read()
            assertTrue(result.custom.single { it.id == original.id }.value == draft)
            assertTrue(result.favorites == setOf(draft))
            assertTrue(result.custom.any { it.value == "(public-other)" })
        } finally {
            onMain { activity.finish() }
            repository.clear()
        }
    }

    private fun verifyConflict(edit: Boolean) {
        repository.clear()
        val original = repository.save(null, "(public-original)", "Original", "", "happy")
        val activity = launch(if (edit) original.id else null)
        try {
            if (edit) {
                await { roots().filterIsInstance<EditText>().size == 3 && dev.zeroinput.ime.ui.EmojiCatalog.isReady }
                onMain { roots().filterIsInstance<EditText>().first().setText("(public-draft)") }
            } else {
                val label = activity.getString(R.string.expression_delete_named, original.name, original.value)
                await { roots().any { it.contentDescription == label } }
                onMain { roots().first { it.contentDescription == label }.performClick() }
                await { roots().filterIsInstance<TextView>().any { it.text == activity.getString(R.string.delete) } }
            }
            val newer = repository.save(original, "(public-updated)", "Updated", "", "happy")
            repository.favorite(newer.value, true)
            if (edit) graph.notifyExpressionsChanged()
            val expected = repository.snapshot()
            onMain { button(activity.getString(if (edit) R.string.save else R.string.delete)).performClick() }
            await { repository.revision() != expected.revision || roots().any { it.id == R.id.management_status_retry } }
            assertTrue(repository.snapshot() == expected)
            onMain {
                val message = activity.findViewById<TextView>(R.id.management_status_message)
                assertTrue(message.text == activity.getString(R.string.expression_entry_changed))
                if (edit) {
                    assertTrue(roots().filterIsInstance<EditText>().first().text.toString() == "(public-draft)")
                    button(activity.getString(R.string.cancel)).performClick()
                }
                activity.findViewById<View>(R.id.management_status_retry).performClick()
            }
            await { roots().filterIsInstance<TextView>().any { it.text.toString() == newer.value } }
            assertTrue(repository.snapshot() == expected)
        } finally {
            onMain { activity.finish() }
            repository.clear()
        }
    }

    @Test fun managementAndDraftsAreSecureAndLeavingDiscardsUnsavedContent() {
        var activity: ExpressionManagerActivity? = null
        try {
            activity = launch()
            await { roots().any { it.isEnabled && it.contentDescription?.toString() == activity.getString(R.string.expression_add_custom) } }
            onMain {
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                roots().first { it.contentDescription?.toString() == activity.getString(R.string.expression_add_custom) }.performClick()
            }
            await { roots().filterIsInstance<EditText>().size == 3 }
            val fields = mutableListOf<EditText>()
            onMain {
                fields += roots().filterIsInstance<EditText>()
                fields[0].setText("(unsaved-public-fixture)")
                assertTrue(fields.all { !it.isSaveEnabled && it.imeOptions and android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 })
                activity.finish()
            }
            instrumentation.waitForIdleSync()
            onMain { assertTrue(fields.all { it.text.isEmpty() }) }
        } finally { activity?.let { onMain { it.finish() } } }
    }

    private fun launch(id: String? = null) = instrumentation.startActivitySync(
        Intent(instrumentation.targetContext, ExpressionManagerFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(ExpressionManagerActivity.EDIT_ID, id)) as ExpressionManagerActivity

    private fun button(label: String) = roots().filterIsInstance<TextView>().first { it.isShown && it.text.toString() == label }
    private fun roots() = WindowInspector.getGlobalWindowViews().flatMap(::descendants).filter { it.isShown }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Expression fixture UI did not reach the expected state")
    }
    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }
}
