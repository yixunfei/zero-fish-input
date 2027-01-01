package dev.zeroinput.ime.ai

import android.app.Application
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.program.AiLocalProgramView
import dev.zeroinput.ime.ai.workflow.AiLocalWorkflowActivity.Phase
import dev.zeroinput.ime.ai.workflow.AiLocalWorkflowView
import dev.zeroinput.ime.ui.hasRejectedEdit
import dev.zeroinput.program.LocalProgram
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class LocalWorkbenchFieldTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)

    @Test fun wholeFieldReplacementPreservesTheWorkflowDraftAndNeverNotifiesAnEdit() {
        val view = AiLocalWorkflowView(context)
        var edits = 0
        view.bind({}, {}, {}, {}, {}, {}, {}, {}, { edits++ }, {
            view.notice(R.string.ai_workflow_invalid_template)
            view.present(Phase.EDIT, true, null, null, null)
        })
        val field = view.findViewById<EditText>(R.id.ai_workflow_columns)
        val status = view.findViewById<TextView>(R.id.ai_workflow_status)
        field.setText("name:text")
        edits = 0
        field.setText("x".repeat(2_049))
        assertEquals(0, edits)
        assertTrue(field.text.contentEquals("name:text"))
        assertEquals(context.getText(R.string.ai_workflow_invalid_template), status.text)
        assertTrue(field.hasRejectedEdit())
        field.setText("name:text")
        assertFalse(field.hasRejectedEdit())
        field.setText("item:text")
        assertEquals(1, edits)
        assertTrue(status.text.isNullOrEmpty())
    }

    @Test fun programFieldsRejectOversizedWholeEditsWithoutLosingCurrentContentOrWarning() {
        val view = AiLocalProgramView(context)
        view.bind({}, {}, {}, {}, { view.show(null) })
        view.controls(enabled = true, busy = false)
        val status = view.findViewById<TextView>(R.id.ai_local_status)
        for ((id, limit) in listOf(R.id.ai_local_source to LocalProgram.MAX_SOURCE_BYTES,
                R.id.ai_local_parameters to LocalProgram.MAX_DATA_BYTES)) {
            val field = view.findViewById<EditText>(id)
            field.setText("123")
            val excess = "x".repeat(limit + 1)
            field.setText(excess)
            assertTrue(field.text.contentEquals("123"))
            assertEquals(context.getText(R.string.ai_local_input_size), status.text)
            field.text.append(excess)
            field.text.replace(0, 1, excess)
            assertTrue(field.text.contentEquals("123"))
            assertEquals(context.getText(R.string.ai_local_input_size), status.text)
            field.setText("456")
            assertTrue(status.text.isNullOrEmpty())
        }
    }
}
