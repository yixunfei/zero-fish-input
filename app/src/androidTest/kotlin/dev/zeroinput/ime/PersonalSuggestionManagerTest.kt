package dev.zeroinput.ime

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.PagedPersonalizationStore
import dev.zeroinput.ime.management.ManagementTaskRunner
import dev.zeroinput.ime.settings.UserDictionaryActivity
import dev.zeroinput.ime.settings.UserPhraseEdit
import dev.zeroinput.ime.settings.UserPhraseEditor
import dev.zeroinput.userdata.UserTerm
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PersonalSuggestionManagerTest {
    @Test fun savedPhraseChangesReachCandidatesEvenWhenThePageDiscardsItsCallback() {
        val graph = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication).graph
        val repository = graph.userLexicon
        val queue = graph.personalization as PagedPersonalizationStore
        val language = InputLanguage.CHINESE
        val code = "fixture" + java.util.UUID.randomUUID().toString().replace("-", "")
        val ui = LinkedBlockingQueue<() -> Unit>()
        val worker = Executors.newSingleThreadExecutor()
        val tasks = ManagementTaskRunner(worker, { ui.add(it) }, { true }, {}, { throw it })
        fun page() = queue.suggestionPage(code, language, 0, 8)
        fun awaitCandidate(text: String) {
            val end = android.os.SystemClock.uptimeMillis() + 5000
            while (page().items.singleOrNull()?.text != text) {
                assertTrue("Candidate did not load", android.os.SystemClock.uptimeMillis() < end)
                android.os.SystemClock.sleep(20)
            }
        }
        fun discardCompletion(write: (() -> Boolean) -> Unit) {
            tasks.execute(write) { fail("Stopped page received a result") }
            val posted = checkNotNull(ui.poll(5, TimeUnit.SECONDS))
            tasks.cancel()
            posted()
        }
        val original = repository.addPhrase(code, "公开甲", language, 3)
        try {
            queue.invalidatePendingWrites()
            awaitCandidate(original.value)
            val before = page().revision
            assertTrue(queue.canSelectSuggestion(before))
            val lateUse = queue.prepareUsageRecord(original.id)
            discardCompletion { current ->
                repository.updatePhrase(original, code, "公开乙", language, 7, isCurrent = current)
            }
            val edited = repository.search(code).single()
            assertTrue(edited.value == "公开乙")
            assertFalse(queue.canSelectSuggestion(before))
            assertTrue(page().revision != before && page().items.none { it.text == original.value })
            lateUse()
            awaitCandidate(edited.value)
            val after = page().revision
            assertTrue(queue.canSelectSuggestion(after))
            assertFalse(queue.canSelectSuggestion(before))
            assertEquals(7, repository.search(code).single().frequency)
            discardCompletion { current -> repository.remove(edited, isCurrent = current) }
            assertTrue(repository.search(code).isEmpty())
            assertFalse(queue.canSelectSuggestion(after))
            assertTrue(page().items.isEmpty())
        } finally {
            tasks.close()
            worker.shutdownNow()
            repository.search(code).singleOrNull { it.id == original.id }?.let { repository.remove(it) }
            queue.invalidatePendingWrites()
        }
    }

    @Test fun landscapeEditorKeepsFieldsScrollableAndActionsVisible() {
        ActivityScenario.launch(UserDictionaryActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            val rotationDeadline = android.os.SystemClock.uptimeMillis() + 5_000
            var landscape = false
            while (!landscape && android.os.SystemClock.uptimeMillis() < rotationDeadline) {
                scenario.onActivity { landscape = it.resources.configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE }
                if (!landscape) android.os.SystemClock.sleep(20)
            }
            assertTrue("Android must deliver the requested landscape configuration", landscape)
            lateinit var dialog: AlertDialog
            scenario.onActivity { activity ->
                assertEquals(android.content.res.Configuration.ORIENTATION_LANDSCAPE,
                    activity.resources.configuration.orientation)
                dialog = UserPhraseEditor.show(activity,
                    UserTerm("fixture", "cs", "测试", InputLanguage.CHINESE, 3, 0), { false }) { _, _ -> }
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity { activity ->
                val root = checkNotNull(dialog.window).decorView
                val scroll = descendants(root).filterIsInstance<android.widget.ScrollView>()
                    .single { fields(it).isNotEmpty() }
                assertTrue(scroll.height >= 48 * activity.resources.displayMetrics.density)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isShown)
                fields(root).forEach { field ->
                    assertTrue(descendants(root).filterIsInstance<android.widget.TextView>()
                        .any { it.labelFor == field.id && it.text == field.hint })
                }
                scroll.isSmoothScrollingEnabled = false
                scroll.fullScroll(View.FOCUS_DOWN)
            }
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                val root = checkNotNull(dialog.window).decorView
                val languages = descendants(root).filterIsInstance<android.widget.RadioGroup>().single()
                val visible = android.graphics.Rect()
                assertTrue(languages.getGlobalVisibleRect(visible))
                assertEquals(languages.height, visible.height())
                dialog.dismiss()
            }
        }
    }

    @Test fun editorValidatesWeightRetainsIdentityFieldsAndClearsDismissedContent() {
        ActivityScenario.launch(UserDictionaryActivity::class.java).use { scenario ->
            for ((width, height) in listOf(320 to 600, 411 to 800, 800 to 320)) {
                var saved: UserPhraseEdit? = null
                lateinit var dialog: AlertDialog
                lateinit var fields: List<EditText>
                scenario.onActivity { activity ->
                    val term = UserTerm("fixture", "cs", "测试", InputLanguage.CHINESE, 123456, 0)
                    dialog = UserPhraseEditor.show(activity, term, { false }) { value, _ -> saved = value }
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    val window = checkNotNull(dialog.window)
                    assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    val root = window.decorView
                    val density = activity.resources.displayMetrics.density
                    root.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                    fields = fields(root)
                    assertEquals(3, fields.size)
                    assertTrue(fields.all { !it.isSaveEnabled && it.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO })
                    val weight = fields.single { it.hint == activity.getString(R.string.user_dictionary_frequency) }
                    assertEquals("123456", weight.text.toString())
                    val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
                    root.draw(android.graphics.Canvas(bitmap))
                    java.io.File(activity.filesDir, "personal-manager-$width.png").outputStream().use {
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                    bitmap.recycle()
                    weight.setText("0")
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertNull(saved)
                    assertNotNull(weight.error)
                    weight.setText("4")
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertEquals(UserPhraseEdit("cs", "测试", InputLanguage.CHINESE, 4), saved)
                    assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).width > 0)
                    dialog.dismiss()
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { assertTrue(fields.all { it.text.isEmpty() }) }
            }
        }
    }

    @Test fun bundledPinyinSearchFindsAnEncryptedPhraseSavedWithAnUnrelatedShortcut() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as ZeroInputApplication
        val repository = application.graph.userLexicon
        val term = repository.addPhrase("zz-personal-search-fixture", "测试", InputLanguage.CHINESE, 3)
        try {
            for (query in listOf("ceshi", "ce shi", "cs")) {
                assertTrue(repository.search(query).any { it.id == term.id })
            }
            repository.updatePhrase(term, "zz-personal-search-fixture", "测试", InputLanguage.CHINESE, 6)
            assertEquals(6, repository.search("ceshi").first { it.id == term.id }.frequency)
        } finally {
            repository.search(term.shortcut).singleOrNull { it.id == term.id }?.let { repository.remove(it) }
            application.graph.personalization.invalidatePendingWrites()
        }
    }

    private fun fields(view: View): List<EditText> = if (view is EditText) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { fields(view.getChildAt(it)) }
        else emptyList()

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        else emptyList()
}
