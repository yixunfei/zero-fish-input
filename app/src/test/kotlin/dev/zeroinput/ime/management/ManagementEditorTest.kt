package dev.zeroinput.ime.management

import android.os.Looper
import android.view.ViewGroup
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.descendants
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputLayout
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.R
import dev.zeroinput.ime.expressions.ExpressionEditorDialog
import dev.zeroinput.ime.expressions.ExpressionManagerActivity
import dev.zeroinput.ime.settings.UserDictionaryActivity
import dev.zeroinput.ime.ui.EmojiCatalog
import dev.zeroinput.userdata.ExpressionLimits
import dev.zeroinput.userdata.UserPhraseLimits
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.PersonalExpressionRepository
import dev.zeroinput.userdata.UserLexiconRepository
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ZeroInputApplication::class)
class ManagementEditorTest {
    @Test fun failedCatalogCanBeRetriedWithoutLosingTheDraftOrSkippingDuplicateChecks() {
        val host = Robolectric.buildActivity(ExpressionManagerActivity::class.java).setup()
        var retries = 0
        var writes = 0
        val editor = ExpressionEditorDialog(host.get(), null, { retries++ }) { writes++ }
        val dialog = editor.dialog
        try {
            dialog.show()
            shadowOf(Looper.getMainLooper()).idle()
            val (value, name) = fields(dialog)
            value.setText("∞")
            name.setText("sample")
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val retry = root(dialog).descendants.filterIsInstance<android.widget.Button>()
                .single { it.text == host.get().getString(R.string.expression_catalog_retry) }
            editor.renderCatalog(false)
            assertTrue(retry.visibility == android.view.View.VISIBLE)
            save.performClick()
            retry.performClick()
            assertEquals(1, retries)
            editor.renderCatalog(null)
            assertFalse(save.isEnabled)
            assertTrue(retry.visibility == android.view.View.GONE)
            save.performClick()
            assertEquals(0, writes)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!EmojiCatalog.isReady && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue(EmojiCatalog.isReady)
            editor.renderCatalog(true)
            assertTrue(save.isEnabled)
            assertTrue(value.text.toString() == "∞" && name.text.toString() == "sample")
            save.performClick()
            assertEquals(0, writes)
            value.setText("public-fixture")
            save.performClick()
            assertEquals(1, writes)
        } finally {
            dialog.dismiss()
            host.pause().stop().destroy()
        }
    }

    @Test fun phraseReplacementRejectsTheWholePasteAndAcceptsTheExactLimit() =
        withEditor(UserDictionaryActivity::class.java) { dialog, store, _ ->
            val (code, phrase, weight) = fields(dialog)
            for ((field, limit) in listOf(code to UserPhraseLimits.MAX_SHORTCUT_LENGTH,
                    phrase to UserPhraseLimits.MAX_VALUE_LENGTH)) {
                field.setText("previous")
                val full = "a".repeat(limit - 2) + "e\u0301"
                field.text.replace(0, field.length(), "x$full")
                assertTrue(field.text.toString() == "previous")
                assertNotNull(field.error)
                field.text.replace(0, field.length(), full)
                assertTrue(field.text.toString() == full)
                assertNull(field.error)
            }
            weight.text.replace(0, weight.length(), "10000001")
            assertTrue(weight.text.toString() == "1")
            assertNotNull(weight.error)
            weight.text.replace(0, weight.length(), "1000000")
            assertTrue(weight.text.toString() == "1000000")
            assertNull(weight.error)
            assertEquals(0, store.writes.get())
        }

    @Test fun expressionReplacementKeepsTheSelectionWhenAnEmojiWouldExceedTheLimit() =
        withEditor(ExpressionManagerActivity::class.java) { dialog, store, _ ->
            val limits = listOf(ExpressionLimits.TEXT, ExpressionLimits.NAME, ExpressionLimits.KEYWORDS)
            val layouts = root(dialog).descendants.filterIsInstance<TextInputLayout>().toList()
            assertEquals(limits.size, layouts.size)
            layouts.zip(limits).forEach { (layout, limit) ->
                val field = checkNotNull(layout.editText)
                val original = "a".repeat(limit)
                field.setText(original)
                field.text.replace(1, 2, "🙂")
                assertTrue(field.text.toString() == original)
                assertNotNull(layout.error)
                field.text.replace(1, 3, "🙂")
                assertTrue(field.text.toString() == original.replaceRange(1, 3, "🙂"))
                assertNull(layout.error)
            }
            assertEquals(0, store.writes.get())
        }

    @Test fun phraseEditorKeepsInvalidTextOutOfStorageAndMarksTheOffendingField() =
        withEditor(UserDictionaryActivity::class.java) { dialog, store, _ ->
            val (code, phrase, weight) = fields(dialog)
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            code.setText("code")
            for (invalid in listOf("", "  ", "two\twords", "bad\u0000", "\uD800")) {
                phrase.setText(invalid)
                save.performClick()
                assertNotNull(phrase.error)
                assertNull(code.error)
                assertNull(weight.error)
                assertTrue(save.isEnabled)
                phrase.setText("public")
                assertNull(phrase.error)
            }
            code.setText("x\ty")
            save.performClick()
            assertNotNull(code.error)
            assertNull(phrase.error)
            code.setText("code")
            assertNull(code.error)
            assertEquals(0, store.writes.get())
        }

    @Test fun phraseSaveLocksTheWholeFormUntilFailureAndAllowsExplicitRetry() =
        withEditor(UserDictionaryActivity::class.java, ::exercisePendingSave)

    @Test fun expressionSaveLocksTheWholeFormUntilFailureAndAllowsExplicitRetry() =
        withEditor(ExpressionManagerActivity::class.java, ::exercisePendingSave)

    private fun exercisePendingSave(dialog: AlertDialog, store: SlowStore, settle: () -> Unit) {
        val fields = fields(dialog)
        fields[0].setText("public-fixture")
        fields[1].setText("sample")
        val choices = root(dialog).descendants.filter { it is RadioButton || it is Spinner }.toList()
        assertTrue(choices.isNotEmpty())
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        val label = save.text.toString()
        save.performClick()
        assertTrue(store.entered.await(5, TimeUnit.SECONDS))
        assertTrue(fields.all { !it.isEnabled } && choices.all { !it.isEnabled })
        assertFalse(save.isEnabled || cancel.isEnabled)
        assertNotEquals(label, save.text.toString())
        save.performClick()
        cancel.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog.isShowing)
        store.release.countDown()
        settle()
        assertEquals(1, store.writes.get())
        assertTrue(dialog.isShowing && save.isEnabled && cancel.isEnabled)
        assertEquals(label, save.text.toString())
        assertTrue(fields.all { it.isEnabled } && choices.all { it.isEnabled })
        assertTrue(fields[0].text.isNotEmpty())
        save.performClick()
        settle()
        assertEquals(2, store.writes.get())
        assertFalse(dialog.isShowing)
        assertTrue(fields.all { it.text.isEmpty() })
    }

    private fun <T : AppCompatActivity> withEditor(type: Class<T>, test: (AlertDialog, SlowStore, () -> Unit) -> Unit) {
        val store = SlowStore()
        val app = RuntimeEnvironment.getApplication() as ZeroInputApplication
        val phrases = type == UserDictionaryActivity::class.java
        val slot = app.graph.javaClass.getDeclaredField(if (phrases) "userLexicon" else "expressions")
            .apply { isAccessible = true }
        val previous = slot.get(app.graph)
        val page = Robolectric.buildActivity(type)
        try {
            slot.set(app.graph, if (phrases) UserLexiconRepository(store) else PersonalExpressionRepository(store))
            val activity = page.setup().get()
            val worker = type.getDeclaredField("worker").apply { isAccessible = true }.get(activity) as ExecutorService
            fun settle() = repeat(2) {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
            }
            settle()
            if (!phrases) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!EmojiCatalog.isReady && System.nanoTime() < deadline) Thread.sleep(10)
                assertTrue(EmojiCatalog.isReady)
            }
            val toolbar = (activity.window.decorView as ViewGroup).descendants.filterIsInstance<MaterialToolbar>().single()
            assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
            shadowOf(Looper.getMainLooper()).idle()
            test(ShadowDialog.getLatestDialog() as AlertDialog, store, ::settle)
        } finally {
            store.release.countDown()
            page.pause().stop().destroy()
            slot.set(app.graph, previous)
        }
    }

    private fun root(dialog: AlertDialog) = checkNotNull(dialog.window).decorView as ViewGroup
    private fun fields(dialog: AlertDialog) = root(dialog).descendants.filterIsInstance<EditText>().toList()

    private class SlowStore : EncryptedStore {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val writes = AtomicInteger()
        override fun read(): ByteArray? = null
        override fun delete(deleteKey: Boolean) = Unit
        override fun write(plaintext: ByteArray) {
            if (writes.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                throw IOException()
            }
        }
    }
}
