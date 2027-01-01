package dev.zeroinput.ime.ai.workflow

import android.app.Application
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ai.workflow.AiLocalWorkflowActivity.Phase
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiLocalWorkflowViewTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
    private val panel = AiLocalWorkflowView(context)
    private val stage = panel.findViewById<TextView>(R.id.ai_workflow_status)
    private val columns = panel.findViewById<EditText>(R.id.ai_workflow_columns)

    init {
        panel.bind({}, panel::loadExample, {}, {}, {}, {}, {}, {}, {}, { show(R.string.ai_workflow_invalid_template) })
    }

    @Test fun correctingEitherFieldOrLoadingAnExampleClearsOnlyStaleValidation() {
        show(R.string.ai_workflow_invalid_template)
        panel.findViewById<View>(R.id.ai_workflow_template).performClick()
        assertEquals(View.GONE, stage.visibility)
        show(R.string.ai_workflow_invalid_csv)
        columns.text.replace(0, 4, "item")
        assertEquals(View.GONE, stage.visibility)
        for (notice in listOf(R.string.ai_workflow_empty_csv, R.string.ai_workflow_large_csv,
            R.string.ai_workflow_csv_encoding, R.string.ai_workflow_busy)) {
            show(notice)
            columns.append(" ")
            assertEquals(View.GONE, stage.visibility)
        }
        show(R.string.ai_workflow_invalid_template)
        panel.findViewById<EditText>(R.id.ai_workflow_steps).append(" ")
        assertEquals(View.GONE, stage.visibility)
        show(R.string.ai_workflow_uncertain)
        panel.loadExample()
        assertEquals(context.getText(R.string.ai_workflow_uncertain), stage.text)
        assertEquals(View.VISIBLE, stage.visibility)
    }

    @Test fun rejectedInsertionOrReplacementKeepsBothDraftAndCurrentMessage() {
        columns.setText("name:text")
        columns.append("a".repeat(2_049))
        assertEquals(context.getText(R.string.ai_workflow_invalid_template), stage.text)
        columns.text.replace(0, 4, "b".repeat(2_049))
        assertEquals("name:text", columns.text.toString())
        assertEquals(context.getText(R.string.ai_workflow_invalid_template), stage.text)
        assertEquals(View.VISIBLE, stage.visibility)
        columns.text.replace(0, 4, "item")
        assertEquals(View.GONE, stage.visibility)
    }

    private fun show(message: Int) {
        panel.notice(message)
        panel.present(Phase.EDIT, true, null, null, null)
    }
}
