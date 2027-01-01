package dev.zeroinput.ime.ai

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.AiSkillRepository
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiExtensionDialogsTest {
    @Test fun skillFieldsRejectOversizedReplacementsWithoutSavingOldOrPartialValues() = host { activity ->
        val saved = mutableListOf<AiSkill>()
        val existing = AiSkill("skill", "Public", "Brief", "Original", listOf("files/read"))
        val editor = AiSkillEditorDialog.show(activity, existing, null, { true }) { skill, done ->
            saved += skill
            done(AiSkillSaveResult.SAVED)
        }
        try {
            val fields = descendants(requireNotNull(editor.window).decorView).filterIsInstance<EditText>()
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            fields.zip(listOf(80, 512, AiSkill.MAX_BYTES, 1_552)).forEach { (field, limit) ->
                val original = field.text.toString()
                field.text.replace(0, field.length(), "x".repeat(limit + 1))
                assertTrue(field.text.contentEquals(original))
                assertNotNull(field.error)
                save.performClick()
                assertTrue(editor.isShowing && saved.isEmpty())
                field.setText(original)
                assertNull(field.error)
            }
            fields.first().setText("s".repeat(80))
            save.performClick()
            assertEquals(80, saved.single().name.length)
        } finally { editor.dismiss() }
    }

    @Test fun importedSkillMustFitWithItsNameAndDescriptionBeforeSaving() = host { activity ->
        val draft = AiSkillDocument.parse("x".repeat(AiSkill.MAX_BYTES))
        val saved = mutableListOf<AiSkill>()
        val editor = AiSkillEditorDialog.show(activity, null, draft, { true }) { skill, done ->
            saved += skill
            done(AiSkillSaveResult.SAVED)
        }
        try {
            val views = descendants(requireNotNull(editor.findViewById<View>(android.R.id.content)))
            val fields = views.filterIsInstance<EditText>()
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            fun checkExcess(count: Int) {
                save.performClick()
                assertTrue(editor.isShowing)
                assertTrue(saved.isEmpty())
                val message = activity.resources.getQuantityString(R.plurals.ai_skill_shorten, count, count)
                assertTrue(views.filterIsInstance<TextView>().any { it.text == message })
            }
            fields[0].setText("S")
            checkExcess(1)
            fields[0].setText("N".repeat(80))
            fields[1].setText("Info")
            checkExcess(84)
            fields[2].setText("x".repeat(AiReference.MAX_CONTEXT_CHARS - 84))
            save.performClick()
            assertEquals(AiReference.MAX_CONTEXT_CHARS, AiWorkspaceContext(skills = saved).characterCount)
        } finally { editor.dismiss() }
    }

    @Test fun multibyteInstructionsStillRespectTheIndependentByteLimit() = host { activity ->
        val saved = mutableListOf<AiSkill>()
        val editor = AiSkillEditorDialog.show(activity, null, null, { true }) { skill, done ->
            saved += skill
            done(AiSkillSaveResult.SAVED)
        }
        try {
            val fields = descendants(requireNotNull(editor.findViewById<View>(android.R.id.content))).filterIsInstance<EditText>()
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            fields[0].setText("S")
            fields[2].setText("\uFEFF  ")
            save.performClick()
            assertTrue(saved.isEmpty())
            fields[2].setText("字".repeat(AiSkill.MAX_BYTES / 3 + 1))
            save.performClick()
            assertTrue(saved.isEmpty())
            fields[2].setText("字".repeat(AiSkill.MAX_BYTES / 3))
            save.performClick()
            assertEquals(1, saved.size)
        } finally { editor.dismiss() }
    }

    @Test fun skillSaveCanFailImmediatelyAndCanBeRetriedWithoutLosingTheDraft() = host { activity ->
        var attempts = 0
        lateinit var complete: (AiSkillSaveResult) -> Unit
        val draft = AiSkillDocument.Draft("Public", "Fixture", "Text".repeat(1_000), listOf("files/read"))
        val editor = AiSkillEditorDialog.show(activity, null, draft, { true }) { value, done ->
            assertTrue(value.instructions == draft.instructions)
            if (++attempts == 1) done(AiSkillSaveResult.NOT_SAVED) else complete = done
        }
        try {
            val views = descendants(requireNotNull(editor.findViewById<View>(android.R.id.content)))
            val fields = views.filterIsInstance<EditText>()
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            save.performClick()
            assertTrue(editor.isShowing && save.isEnabled && fields.all { it.isEnabled })
            assertTrue(views.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.ai_library_not_saved) })
            assertTrue(fields[2].text.toString() == draft.instructions)
            save.performClick()
            assertTrue(editor.isShowing && !save.isEnabled && fields.none { it.isEnabled })
            save.performClick()
            assertEquals(2, attempts)
            complete(AiSkillSaveResult.NOT_SAVED)
            assertTrue(editor.isShowing && save.isEnabled && fields.all { it.isEnabled })
            assertTrue(fields[2].text.toString() == draft.instructions)
            save.performClick()
            complete(AiSkillSaveResult.SAVED)
            assertFalse(editor.isShowing)
        } finally { editor.dismiss() }
    }

    @Test fun closingDuringSaveClearsTheSkillAndIgnoresLateFailure() = host { activity ->
        lateinit var complete: (AiSkillSaveResult) -> Unit
        val existing = AiSkill("skill", "Public", "Fixture", "Original", listOf("files/read"))
        val editor = AiSkillEditorDialog.show(activity, existing, null, { true }) { _, done -> complete = done }
        val views = descendants(requireNotNull(editor.findViewById<View>(android.R.id.content)))
        editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        editor.dismiss()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        complete(AiSkillSaveResult.NOT_SAVED)
        assertFalse(editor.isShowing)
        assertTrue(views.filterIsInstance<EditText>().all { it.text.isEmpty() })
    }

    @Test fun uncertainSkillSaveLeavesTheDraftVisibleButCannotRepeatTheWrite() = host { activity ->
        var attempts = 0
        val existing = AiSkill("skill", "Public", "", "Original")
        val editor = AiSkillEditorDialog.show(activity, existing, null, { true }) { _, done ->
            attempts++
            done(AiSkillSaveResult.CONFLICT)
        }
        try {
            val views = descendants(requireNotNull(editor.findViewById<View>(android.R.id.content)))
            val instructions = views.filterIsInstance<EditText>()[2]
            instructions.setText("Public edit")
            val save = editor.getButton(AlertDialog.BUTTON_POSITIVE)
            save.performClick()
            assertTrue(editor.isShowing && !save.isEnabled && !instructions.isEnabled)
            assertTrue(instructions.text.toString() == "Public edit")
            assertTrue(views.filterIsInstance<TextView>().any { it.text == activity.getString(R.string.ai_library_save_conflict) })
            assertTrue(editor.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled)
            save.performClick()
            assertEquals(1, attempts)
        } finally { editor.dismiss() }
    }

    @Test fun summaryRequiresSeparateSendAndApplyAndCloseDiscardsLateResult() = host { activity ->
        val state = AiContextState(messages = List(4) { AiMessage(if (it % 2 == 0) AiRole.USER else AiRole.ASSISTANT, "Public $it") },
            selectedHistory = setOf(0, 1, 2, 3))
        var requests = 0; var applied = 0; var cancelled = 0
        var deliver: ((Result<AiCompactionProposal>) -> Unit)? = null
        fun review() = AiCompactionDialog(activity, AiCompactionInput(state),
            { requests++; deliver = it; true }, { applied++; true }, { cancelled++ })
        val first = review(); first.show()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertEquals(0, requests)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertEquals(1, requests); assertEquals(0, applied)
        deliver!!(Result.success(AiCompactionProposal(state.revision, "Public summary")))
        assertEquals(0, applied)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertEquals(1, applied)
        val second = review(); second.show()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        second.close()
        deliver!!(Result.success(AiCompactionProposal(state.revision, "Late public summary")))
        assertEquals(1, applied); assertEquals(1, cancelled)
        val third = review(); third.show()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        deliver!!(Result.success(AiCompactionProposal(state.revision, "Unapplied public summary")))
        third.close()
        assertEquals(1, applied); assertEquals(2, cancelled)
    }

    @Test fun skillSelectionExplainsOnlyMissingRequirements() = host { activity ->
        val repo = AiSkillRepository(object : EncryptedStore {
            var bytes: ByteArray? = null
            override fun read() = bytes?.copyOf()
            override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf() }
            override fun delete(deleteKey: Boolean) { bytes = null }
        })
        val skills = listOf(
            AiSkill("a", "No tools", "", "Summarize"),
            AiSkill("b", "Read", "", "Read file", listOf("files/read")),
            AiSkill("c", "Both", "", "Find in file", listOf("files/read", "files/search")),
        )
        repo.write(0, AiSkillLibrary(skills = skills)) { true }
        val review = AiSkillSelectionDialog(activity, repo, Executor { it.run() }, AiDataGeneration(), { it(); true },
            AiContextState(), { true }, {}, { true }, setOf("files/read"))
        try {
            review.show()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val views = descendants(requireNotNull(dialog.findViewById<View>(android.R.id.content)))
            assertEquals(listOf(true, true, false), views.filterIsInstance<CheckBox>().map { it.isEnabled })
            val messages = views.filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(activity.getString(R.string.ai_skill_unsupported, "files/search") in messages)
            assertTrue(messages.none { "files/read" in it })
        } finally { review.close() }
    }

    @Test fun unsupportedSkillsAreDisabledAndLibraryChangesRequireNewReview() = host { activity ->
        val repo = AiSkillRepository(object : EncryptedStore {
            var bytes: ByteArray? = null
            override fun read() = bytes?.copyOf()
            override fun write(plaintext: ByteArray) { bytes = plaintext.copyOf() }
            override fun delete(deleteKey: Boolean) { bytes = null }
        })
        val safe = AiSkill("safe", "Public recipe", "", "Be concise")
        val unsupported = AiSkill("tool", "Needs tool", "", "Use file", listOf("files/read"))
        val oversized = AiSkill("large", "S", "", "x".repeat(AiSkill.MAX_BYTES))
        repo.write(0, AiSkillLibrary(skills = listOf(safe, unsupported, oversized))) { true }
        var applied = 0
        val review = AiSkillSelectionDialog(activity, repo, Executor { it.run() }, AiDataGeneration(), { it(); true },
            AiContextState(), { true }, {}, { applied++; true })
        try {
            review.show()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            val boxes = descendants(dialog.findViewById(android.R.id.content)!!).filterIsInstance<CheckBox>()
            assertEquals(0, applied); assertFalse(boxes[1].isEnabled)
            assertFalse(boxes[2].isEnabled)
            assertEquals(oversized.instructions.length, repo.read().skills.last().instructions.length)
            boxes[0].performClick()
            repo.write(1, AiSkillLibrary(skills = listOf(AiSkill("safe", "Changed", "", "Changed instructions")))) { true }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(0, applied)
            val refreshed = descendants(dialog.findViewById(android.R.id.content)!!).filterIsInstance<CheckBox>().single()
            assertFalse(refreshed.isChecked)
            refreshed.performClick(); dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            assertEquals(1, applied)
        } finally { review.close() }
    }

    private fun host(block: (AppCompatActivity) -> Unit) {
        val owner = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = owner.get(); activity.setTheme(R.style.Theme_ZeroInput); owner.setup()
        try { block(activity) } finally { owner.pause().stop().destroy() }
    }
    private fun descendants(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { descendants(root.getChildAt(it)) } else emptyList()
}
