package dev.zeroinput.ime.ai

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ai.api.AiMemory
import dev.zeroinput.ai.api.AiPersona
import dev.zeroinput.ai.api.AiSkill
import dev.zeroinput.ai.api.AiToolDefinition
import dev.zeroinput.ai.api.AiToolEffect
import dev.zeroinput.ai.api.AiToolOrigin
import dev.zeroinput.ai.api.AiToolResult
import dev.zeroinput.ai.api.AiToolResultStatus
import dev.zeroinput.ai.api.AiWorkspaceContext
import dev.zeroinput.ime.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiToolTaskViewTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
    private val panel = AiToolTaskView(context)
    private val definitions = AiFileTools.definitions(emptyList()) + (1..32).map { i ->
        AiToolDefinition("mcp/tool$i", "tool$i", "Tool $i", "Public", "{}", AiToolOrigin.MCP, AiToolEffect.REMOTE)
    }
    private val selected = definitions.drop(1).map { it.id }.toMutableSet()
    private fun render(picking: Boolean = false) {
        panel.configure(definitions, selected, emptyList(), AiWorkspaceContext(), running = false,
            ready = true, model = "Public model", pickingSource = picking)
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun text(label: String) = descendants(panel).filterIsInstance<TextView>().single { it.text.toString() == label }

    @Test fun fileArgumentAndDocumentFailuresShowSeparateLocalMessages() {
        val tool = AiFileTools.definitions(listOf("file1")).single { it.name == AiFileTools.SEARCH }
        for ((message, label) in listOf(
            AiFileToolExecutor.INVALID_ARGUMENTS to R.string.ai_tool_file_arguments_invalid,
            AiFileToolExecutor.DOCUMENT_ERROR to R.string.ai_tool_file_unavailable,
        )) {
            panel.newRun()
            val result = AiToolResult("search", AiToolResultStatus.FAILED, message)
            panel.event(AiToolRunEvent(AiToolRunState.EXECUTING, tool = tool, result = result))
            val expected = context.getString(R.string.ai_tool_result,
                context.getString(R.string.ai_tool_search_file), context.getString(label))
            assertEquals(View.VISIBLE, text(expected).visibility)
        }
    }

    @Test fun lastRoundExplainsTheMissingSummaryWithoutErasingThePreviousWriteResult() {
        val tool = AiFileTools.definitions(emptyList()).single()
        val result = AiToolResult("save", AiToolResultStatus.SUCCESS, "Saved")
        panel.event(AiToolRunEvent(AiToolRunState.EXECUTING, tool = tool, result = result))
        panel.event(AiToolRunEvent(AiToolRunState.FAILED, failure = AiToolRunFailure.ROUND_LIMIT))
        assertEquals(View.VISIBLE, text(context.getString(R.string.ai_tool_round_limit)).visibility)
        val actual = context.getString(R.string.ai_tool_result, context.getString(R.string.ai_tool_save), result.content)
        assertEquals(View.VISIBLE, text(actual).visibility)
        assertFalse(text(context.getString(R.string.ai_tool_approve)).isEnabled)
    }

    @Test fun pendingFileLookupPreventsStartingAndPickingButAllowsClearing() {
        render(picking = true)
        assertFalse(panel.findViewById<View>(R.id.ai_tool_start).isEnabled)
        assertFalse(text(context.getString(R.string.ai_tool_pick)).isEnabled)
        assertTrue(text(context.getString(R.string.ai_tool_clear_files)).isEnabled)
        render()
        assertTrue(panel.findViewById<View>(R.id.ai_tool_start).isEnabled)
        assertTrue(text(context.getString(R.string.ai_tool_pick)).isEnabled)
        assertFalse(text(context.getString(R.string.ai_tool_clear_files)).isEnabled)
    }

    @Test fun removingFilesAndConnectionsRetiresOnlySkillsDependingOnThoseTools() {
        val persona = AiPersona("role", "Public", "", "Public")
        val memory = AiMemory("memory", persona.id, "Public")
        fun skill(id: String, vararg tools: String) = AiSkill(id, id, "", "Public", tools.toList())
        val workspace = AiWorkspaceContext(persona, listOf(memory), listOf(
            skill("independent"), skill("save", "files/save-as"), skill("read", "files/read"),
            skill("search", "files/search"), skill("remote", "web/brave"), skill("both", "web/brave", "files/read")))
        val noFiles = workspace.withoutTools(setOf("files/read", "files/search"))
        assertEquals(listOf("independent", "save", "remote"), noFiles.skills.map { it.id })
        val local = noFiles.withoutTools(setOf("web/brave"))
        assertEquals(listOf("independent", "save"), local.skills.map { it.id })
        assertSame(persona, local.persona)
        assertEquals(listOf(memory), local.memories)
    }

    @Test fun cancellingARequiredToolExplainsWhichOneAndPreventsStartingUntilResolved() {
        val fileTools = AiFileTools.definitions(listOf("file1"))
        val choice = mutableSetOf("files/read", "files/search")
        val workspace = AiWorkspaceContext(skills = listOf(AiSkill("fixture", "Public", "", "Public", listOf("files/read"))))
        fun update(context: AiWorkspaceContext) {
            panel.configure(fileTools, choice, listOf("Public"), context, false, true, "Public model")
        }
        panel.onSelect = { id, checked ->
            if (checked) choice += id else choice -= id
            update(workspace)
        }
        update(workspace)
        val start = panel.findViewById<View>(R.id.ai_tool_start)
        val read = context.getString(R.string.ai_tool_read)
        assertTrue(start.isEnabled)
        assertTrue(text(context.getString(R.string.ai_tool_clear_files)).isEnabled)
        text(read).performClick()
        assertFalse(start.isEnabled)
        assertEquals(setOf("files/search"), choice)
        val warning = text(context.getString(R.string.ai_task_missing_tools, read))
        assertEquals(View.VISIBLE, warning.visibility)
        text(read).performClick()
        assertTrue(start.isEnabled)
        assertEquals(View.GONE, warning.visibility)
        text(read).performClick()
        update(AiWorkspaceContext())
        assertTrue(start.isEnabled)
        assertEquals(View.GONE, warning.visibility)
    }

    @Test fun fullCatalogAllowsDeselectingBeforeChoosingSaveAsAndNeverEnablesAThirtyThirdTool() {
        panel.onSelect = { id, checked ->
            if (checked) selected += id else selected -= id
            render()
        }
        fun save() = text(context.getString(R.string.ai_tool_save)) as CheckBox
        render()
        assertFalse(save().isEnabled)
        assertEquals(View.VISIBLE, text(context.getString(R.string.ai_task_tool_limit, 32)).visibility)
        val first = text("Tool 1")
        assertTrue(first.isEnabled)
        first.performClick()
        assertEquals(31, selected.size)
        assertTrue(save().isEnabled)
        save().performClick()
        assertTrue(save().isChecked)
        assertEquals(32, selected.size)
        assertFalse(text("Tool 1").isEnabled)
        selected += "mcp/tool1"
        render()
        assertFalse(panel.findViewById<View>(R.id.ai_tool_start).isEnabled)
    }
}
