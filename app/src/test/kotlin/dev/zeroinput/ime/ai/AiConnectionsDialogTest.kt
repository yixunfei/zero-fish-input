package dev.zeroinput.ime.ai

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.AiConnectionRepository
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiConnectionsDialogTest {
    @Test fun connectionFieldsKeepTheOriginalValuesAndRejectSaveAfterOversizedInput() {
        val owner = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = owner.get()
        activity.setTheme(R.style.Theme_ZeroInput)
        owner.setup()
        val repository = AiConnectionRepository(Store())
        val review = AiConnectionsDialog(activity, repository, Executor { it.run() }, Executor { fail() },
            AiDataGeneration(), AiDataGeneration(), Handler(Looper.getMainLooper()), { true }, { true },
            {}, { _, _ -> false })
        try {
            review.show()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            descendants(requireNotNull(dialog.window).decorView).filterIsInstance<TextView>()
                .single { it.text.toString() == activity.getString(R.string.ai_remote_add_mcp) }.performClick()
            val form = ShadowDialog.getLatestDialog() as AlertDialog
            val fields = descendants(requireNotNull(form.window).decorView).filterIsInstance<EditText>()
            val save = form.getButton(AlertDialog.BUTTON_POSITIVE)
            fields[0].setText("Public")
            fields[1].setText("https://example.org/mcp")
            fields[2].setText("fixture")
            fields.zip(listOf(64, 2_048, 4_096)).forEach { (field, limit) ->
                val original = field.text.toString()
                field.text.replace(0, field.length(), original.padEnd(limit + 1, 'x'))
                assertTrue(field.text.contentEquals(original))
                assertNotNull(field.error)
                save.performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(form.isShowing && repository.read().connections.isEmpty())
                field.setText(original)
                assertNull(field.error)
            }
            fields[0].setText("x".repeat(64))
            save.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(64, repository.read().connections.single().name.length)
        } finally { review.close(); owner.pause().stop().destroy() }
    }

    @Test fun cancellingAnEditorKeepsTheTaskAndRejectedWritesKeepTheDraftUntilSuccess() {
        val owner = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = owner.get()
        activity.setTheme(R.style.Theme_ZeroInput)
        owner.setup()
        val store = Store()
        val repository = AiConnectionRepository(store)
        val worker = ArrayDeque<Runnable>()
        var reject = false
        val persistence = Executor { if (reject) throw RejectedExecutionException() else worker.add(it) }
        var changes = 0
        val review = AiConnectionsDialog(activity, repository, persistence, Executor { fail() },
            AiDataGeneration(), AiDataGeneration(), Handler(Looper.getMainLooper()), { true }, { true },
            { changes++ }, { _, _ -> false })
        fun drain() {
            while (worker.isNotEmpty()) {
                worker.removeFirst().run()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        try {
            review.show()
            drain()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            fun editor(label: Int): AlertDialog {
                descendants(requireNotNull(dialog.window).decorView).filterIsInstance<TextView>()
                    .single { it.text.toString() == activity.getString(label) }.performClick()
                return ShadowDialog.getLatestDialog() as AlertDialog
            }
            editor(R.string.ai_remote_add_mcp).cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, changes)
            val form = editor(R.string.ai_remote_add_search)
            val fields = descendants(requireNotNull(form.window).decorView).filterIsInstance<EditText>()
            val name = fields.first()
            val token = fields.last()
            name.setText("Public")
            token.setText("fixture")
            val save = form.getButton(AlertDialog.BUTTON_POSITIVE)
            reject = true
            save.performClick()
            assertTrue(form.isShowing && save.isEnabled && name.isEnabled && token.isEnabled)
            assertTrue(token.text.isNotBlank())
            assertTrue(repository.read().connections.isEmpty())
            reject = false
            store.failBeforeWrite = true
            save.performClick()
            assertFalse(save.isEnabled || name.isEnabled || token.isEnabled)
            drain()
            assertTrue(form.isShowing && save.isEnabled && name.isEnabled && token.isEnabled)
            assertFalse(fields[1].isEnabled)
            assertTrue(token.text.isNotBlank())
            store.failBeforeWrite = false
            store.failAfterWrite = true
            save.performClick()
            drain()
            assertFalse(form.isShowing)
            assertTrue(token.text.isEmpty())
            assertEquals(1L, repository.read().revision)
            val previous = changes
            editor(R.string.ai_library_edit).cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(previous, changes)
        } finally { review.close(); owner.pause().stop().destroy() }
    }

    @Test fun navigationAndCatalogReviewNeverSearchAndRevisionsRevokePendingApply() {
        val owner = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = owner.get(); activity.setTheme(R.style.Theme_ZeroInput); owner.setup()
        val store = Store()
        val repository = AiConnectionRepository(store)
        val fixture = AiConnection("fixture", "Public search", AiConnectionKind.BRAVE, AiConnection.BRAVE_ENDPOINT, "public-token")
        repository.write(0, AiConnectionLibrary(connections = listOf(fixture))) { true }
        var networkCalls = 0; var applied = 0
        val transport = object : AiRemoteTransport {
            override fun mcp(connection: AiConnection, body: String, session: String?, cancellation: AiRemoteCancellation): AiRemoteReply { networkCalls++; error("No connection expected") }
            override fun search(connection: AiConnection, query: String, cancellation: AiRemoteCancellation): AiRemoteReply { networkCalls++; error("No query expected") }
        }
        val worker = ArrayDeque<Runnable>(); val revisions = AiDataGeneration()
        var selectedCount = 32
        val review = AiConnectionsDialog(activity, repository, Executor { worker.add(it) }, Executor { worker.add(it) },
            AiDataGeneration(), revisions, Handler(Looper.getMainLooper()), { true }, { true }, {},
            { bundle, selected -> assertEquals(setOf("web/brave"), selected); applied++; bundle.close(); true }, transport,
            selectedToolCount = { selectedCount })
        fun drain() { while (worker.isNotEmpty()) { worker.removeFirst().run(); shadowOf(Looper.getMainLooper()).idle() } }
        try {
            review.show(); drain()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            fun click(label: Int) = descendants(dialog.window!!.decorView).filterIsInstance<TextView>()
                .single { it.text.toString() == activity.getString(label) }.performClick()
            assertEquals(0, networkCalls); assertEquals(0, applied)
            click(R.string.ai_remote_select_search); drain()
            assertEquals(0, networkCalls)
            val tool = descendants(dialog.window!!.decorView).filterIsInstance<CheckBox>().single()
            tool.performClick()
            assertFalse(tool.isChecked)
            assertTrue(descendants(dialog.window!!.decorView).filterIsInstance<TextView>().any {
                it.text.toString() == activity.getString(R.string.ai_task_tool_limit, 32)
            })
            selectedCount = 31
            tool.performClick()
            assertTrue(tool.isChecked)
            click(R.string.ai_remote_apply)
            assertFalse(tool.isEnabled)
            assertFalse(descendants(requireNotNull(dialog.window).decorView).filterIsInstance<TextView>()
                .single { it.text.toString() == activity.getString(R.string.ai_remote_apply) }.isEnabled)
            tool.performClick()
            assertTrue(tool.isChecked)
            revisions.invalidate(); drain()
            assertEquals(0, applied)
            click(R.string.ai_remote_select_search); drain()
            val next = descendants(requireNotNull(dialog.window).decorView).filterIsInstance<CheckBox>().single()
            next.performClick()
            store.failRead = true
            click(R.string.ai_remote_apply); drain()
            assertTrue(next.isChecked && next.isEnabled)
            assertEquals(0, applied)
            store.failRead = false
            click(R.string.ai_remote_apply); drain()
            assertEquals(1, applied); assertEquals(0, networkCalls)
        } finally { review.close(); owner.pause().stop().destroy() }
    }
    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
    private class Store : EncryptedStore {
        var bytes: ByteArray? = null
        var failRead = false
        var failBeforeWrite = false
        var failAfterWrite = false
        override fun read(): ByteArray? { check(!failRead); return bytes?.copyOf() }
        override fun write(plaintext: ByteArray) {
            check(!failBeforeWrite)
            bytes = plaintext.copyOf()
            check(!failAfterWrite)
        }
        override fun delete(deleteKey: Boolean) { bytes = null }
    }
}
