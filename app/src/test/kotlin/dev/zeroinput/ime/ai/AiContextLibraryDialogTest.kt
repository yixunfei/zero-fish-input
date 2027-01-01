package dev.zeroinput.ime.ai

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.AiContextLibraryRepository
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
class AiContextLibraryDialogTest {
    @Test fun oversizedRoleAndMemoryEditsPreserveTheOriginalAndBlockSaveUntilCorrected() {
        val repo = repository()
        withReview(repo) { main, _ ->
            find(main, main.context.getString(R.string.ai_library_new_role)).performClick()
            val editor = ShadowDialog.getLatestDialog() as AlertDialog
            val fields = descendants(requireNotNull(editor.window).decorView).filterIsInstance<EditText>()
            fields[0].setText("Role")
            fields[2].setText("Instructions")
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            fields.zip(listOf(80, 512, 4_096)).forEach { (field, limit) ->
                val before = field.text.toString()
                field.setText("x".repeat(limit + 1))
                assertTrue(field.text.contentEquals(before))
                assertNotNull(field.error)
                save.performClick()
                assertTrue(editor.isShowing && repo.read().personas.isEmpty())
                field.setText("a".repeat(limit))
                assertEquals(limit, field.length())
                assertNull(field.error)
                field.setText(before)
            }
            save.performClick()
            assertEquals(1, repo.read().personas.size)
            find(main, "Role").performClick()
            find(main, main.context.getString(R.string.ai_library_new_memory)).performClick()
            val memory = ShadowDialog.getLatestDialog() as AlertDialog
            val text = descendants(requireNotNull(memory.window).decorView).filterIsInstance<EditText>().single()
            text.setText("x".repeat(2_049))
            assertTrue(text.text.isEmpty())
            assertNotNull(text.error)
            text.setText("a".repeat(2_048))
            text.text.replace(8, 10, "xyz")
            assertTrue(text.text.contentEquals("a".repeat(2_048)))
            assertNotNull(text.error)
            memory.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertTrue(memory.isShowing && repo.read().memories.isEmpty())
            text.text.replace(8, 10, "xy")
            assertNull(text.error)
            memory.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(2_048, repo.read().memories.single().text.length)
        }
    }

    @Test fun navigationAndSaveDoNotApplyUntilExplicitSelectionAndReview() {
        val host = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = host.get(); activity.setTheme(R.style.Theme_ZeroInput); host.setup()
        val repo = repository()
        val applied = mutableListOf<AiWorkspaceContext>()
        val review = AiContextLibraryDialog(activity, repo, Executor { it.run() }, AiDataGeneration(),
            { it(); true }, AiContextState(), { true }, {}, { applied += it; true })
        try {
            review.show()
            val main = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(main.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            find(main, activity.getString(R.string.ai_library_new_role)).performClick()
            val editor = ShadowDialog.getLatestDialog() as AlertDialog
            val inputs = descendants(editor.findViewById(android.R.id.content)!!).filterIsInstance<EditText>()
            inputs[0].setText("Public role"); inputs[2].setText("Use concise prose")
            assertTrue(inputs.all { !it.isSaveEnabled })
            editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals("Public role", repo.read().personas.single().name)
            assertTrue(applied.isEmpty())
            find(main, "Public role").performClick()
            find(main, activity.getString(R.string.ai_library_new_memory)).performClick()
            val memory = ShadowDialog.getLatestDialog() as AlertDialog
            val memoryViews = descendants(memory.findViewById(android.R.id.content)!!)
            assertFalse(memoryViews.filterIsInstance<CheckBox>().single().isChecked)
            memoryViews.filterIsInstance<EditText>().single().setText("Public fact")
            memory.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(repo.read().personas.single().id, repo.read().memories.single().personaId)
            assertTrue(applied.isEmpty())
            descendants(main.findViewById(android.R.id.content)!!).filterIsInstance<CheckBox>().single().performClick()
            find(main, "Public role").performClick()
            main.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals("Public fact", applied.single().memories.single().text)
        } finally { review.close(); host.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun changingRolesDoesNotCarryPrivateMemoriesToTheOtherRole() {
        val role = AiPersona("role", "Role", "", "Concise")
        val fact = AiMemory("fact", role.id, "Public fact")
        val repo = repository()
        repo.write(0, AiContextLibrary(personas = listOf(role), memories = listOf(fact))) { true }
        val selected = AiContextState(workspace = AiWorkspaceContext(role, listOf(fact)))
        withReview(repo, selected) { main, applied ->
            find(main, main.context.getString(R.string.ai_library_default)).performClick()
            main.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertNull(applied.single().persona)
            assertTrue(applied.single().memories.isEmpty())
        }
    }

    @Test fun previewAndApplyIncludeTheRealOverflowAndRecoverAtTheLimit() {
        val memories = List(10) { AiMemory("m$it", null, "x".repeat(2048)) }
        val repo = repository()
        repo.write(0, AiContextLibrary(memories = memories)) { true }
        withReview(repo) { main, _ ->
            val checks = descendants(main.findViewById(android.R.id.content)!!).filterIsInstance<CheckBox>()
            val preview = find(main, main.context.getString(R.string.ai_library_preview))
            val apply = main.getButton(AlertDialog.BUTTON_POSITIVE)
            checks.take(8).forEach { it.performClick() }
            assertTrue(preview.isEnabled && apply.isEnabled)
            for (index in 8..9) {
                checks[index].performClick()
                val count = (index + 1) * 2048
                find(main, main.context.getString(R.string.ai_library_budget, count, AiReference.MAX_CONTEXT_CHARS))
                val excess = count - AiReference.MAX_CONTEXT_CHARS
                find(main, main.context.resources.getQuantityString(R.plurals.ai_library_over_budget, excess, excess))
                assertFalse(preview.isEnabled)
                assertFalse(apply.isEnabled)
            }
            checks.takeLast(2).forEach { it.performClick() }
            assertTrue(preview.isEnabled && apply.isEnabled)
        }
    }

    @Test fun rejectedAndPendingSavesKeepTheDraftUntilConfirmedAndNeverSubmitTwice() {
        val repo = repository()
        var reject = false
        val pending = ArrayDeque<Runnable>()
        val worker = Executor {
            if (reject) throw RejectedExecutionException()
            if (repo.read().revision == 0L) it.run() else pending.addLast(it)
        }
        withReview(repo, worker = worker) { main, _ ->
            find(main, main.context.getString(R.string.ai_library_new_role)).performClick()
            val editor = ShadowDialog.getLatestDialog() as AlertDialog
            val inputs = descendants(editor.findViewById(android.R.id.content)!!).filterIsInstance<EditText>()
            inputs[0].setText("Role")
            inputs[2].setText("Concise")
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            reject = true
            save.performClick()
            assertTrue(editor.isShowing && save.isEnabled && inputs.all { it.isEnabled })
            assertTrue(inputs[2].text.toString() == "Concise")
            find(editor, main.context.getString(R.string.ai_library_not_saved))
            reject = false
            save.performClick()
            assertFalse(editor.isShowing)
            find(main, "Role").performClick()
            find(main, main.context.getString(R.string.ai_library_new_memory)).performClick()
            val memory = ShadowDialog.getLatestDialog() as AlertDialog
            val views = descendants(memory.findViewById(android.R.id.content)!!)
            val text = views.filterIsInstance<EditText>().single()
            val shared = views.filterIsInstance<CheckBox>().single()
            text.setText("Public fact")
            val commit = memory.getButton(AlertDialog.BUTTON_POSITIVE)
            commit.performClick()
            assertTrue(memory.isShowing)
            assertFalse(text.isEnabled || shared.isEnabled || commit.isEnabled)
            assertEquals(main.context.getString(R.string.management_editor_saving), commit.text.toString())
            memory.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(memory.isShowing)
            commit.performClick()
            pending.removeFirst().run()
            assertTrue(pending.isEmpty())
            assertFalse(memory.isShowing)
            assertEquals(1, repo.read().memories.size)
        }
    }

    @Test fun conflictingRoleChangesRequireReloadAndKeepTheDraftReadOnlyUntilClosed() {
        val repo = repository()
        withReview(repo) { main, _ ->
            find(main, main.context.getString(R.string.ai_library_new_role)).performClick()
            val editor = ShadowDialog.getLatestDialog() as AlertDialog
            val inputs = descendants(editor.findViewById(android.R.id.content)!!).filterIsInstance<EditText>()
            inputs[0].setText("Role")
            inputs[2].setText("Draft")
            val other = AiPersona("other", "Other", "", "Public")
            repo.write(0, AiContextLibrary(personas = listOf(other))) { true }
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            save.performClick()
            assertTrue(editor.isShowing && !save.isEnabled && inputs.none { it.isEnabled })
            assertTrue(inputs[2].text.toString() == "Draft")
            find(editor, main.context.getString(R.string.ai_library_save_conflict))
            save.performClick()
            editor.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(inputs.all { it.text.isEmpty() })
            find(main, main.context.getString(R.string.ai_library_retry)).performClick()
            find(main, "Other")
            assertEquals(1L, repo.read().revision)
        }
    }

    private fun withReview(
        repo: AiContextLibraryRepository,
        initial: AiContextState = AiContextState(),
        worker: Executor = Executor { it.run() },
        block: (AlertDialog, List<AiWorkspaceContext>) -> Unit,
    ) {
        val host = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = host.get()
        activity.setTheme(R.style.Theme_ZeroInput)
        host.setup()
        val applied = mutableListOf<AiWorkspaceContext>()
        val review = AiContextLibraryDialog(activity, repo, worker, AiDataGeneration(),
            { it(); true }, initial, { true }, {}, { applied += it; true })
        try {
            review.show()
            block(ShadowDialog.getLatestDialog() as AlertDialog, applied)
        } finally {
            review.close()
            host.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun find(dialog: AlertDialog, text: String): View = descendants(dialog.findViewById(android.R.id.content)!!)
        .filterIsInstance<TextView>().first { it.text.toString() == text }
    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
    private fun repository() = AiContextLibraryRepository(object : EncryptedStore {
        private var bytes: ByteArray? = null
        override fun read() = bytes?.copyOf()
        override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf() }
        override fun delete(deleteKey: Boolean) { bytes = null }
    })
}
