package dev.zeroinput.ime

import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.*
import dev.zeroinput.engine.english.EnglishEngineFactory
import dev.zeroinput.ime.core.*
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Test
import org.junit.runner.RunWith
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Only synthetic task IDs, counters and timing leave the fixture. */
@RunWith(AndroidJUnit4::class)
class TypingTasksTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val graph get() = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
    private val english = EnglishEngineFactory()

    private class Task(val id: Int, val group: String, val code: String, val target: String,
        val suffix: String, val repair: String)

    private fun fixtures(): List<Task> {
        val bytes = instrumentation.context.assets.open("typing-tasks.tsv").use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        check(digest == "94ce488591f00c9d5fb947da9dfdfbc559ae6da17d8854529026330376d6c33e")
        return bytes.decodeToString().trimEnd().lines().map { line ->
            val f = line.split('\t')
            Task(f[0].toInt(), f[1], f[2], f[3], f[4].removePrefix("-"), f[5].removePrefix("-"))
        }.also { tasks ->
            val groups = tasks.groupBy { it.group }
            check(groups.size == 6 && groups.values.all { group -> group.map { it.id } == (1..100).toList() })
        }
    }

    @Test fun developmentTasks() = runTasks(false)
    @Test fun acceptanceTasks() = runTasks(true)

    private fun runTasks(acceptance: Boolean) {
        val groups = fixtures().filter { (it.id % 5 == 0) == acceptance }.groupBy { it.group }
        graph.engineExecutor.submit<Unit> {
            check(graph.rime.warmUp())
            english.prepare()
            for (correct in listOf(false, true)) for ((name, tasks) in groups) {
                if (correct && name == "nine") continue
                val options = ChineseInputOptions(experimentalTypoCorrection = correct,
                    keyboardLayout = if (name == "nine") ChineseKeyboardLayout.NINE_KEY else ChineseKeyboardLayout.FULL)
                val editor = Sink()
                val start = SystemClock.elapsedRealtime()
                val results = InputSessionController(editor, { language ->
                    if (language == InputLanguage.ENGLISH) english.createImmediate()
                    else checkNotNull(graph.rime.createNativeOrNull(options))
                }, NoPersonalData).use { controller ->
                    tasks.map { task -> runTask(task, editor, controller) }
                }
                val key = "${if (acceptance) "check" else "dev"}_${if (correct) "on" else "off"}_$name"
                instrumentation.sendStatus(0, Bundle().apply {
                    putString("road_$key", results.joinToString(";") { it.counts })
                    putLong("road_ms_$key", SystemClock.elapsedRealtime() - start)
                })
                if (correct && name == "initial") {
                    check(results.count { it.complete } >= if (acceptance) 10 else 46) { "Initials coverage fell" }
                }
                if (name == "full" && (!correct || acceptance)) check(results.all { it.complete })
            }
        }.get(10, TimeUnit.MINUTES)
    }

    private class Result(val complete: Boolean, val counts: String)

    private fun runTask(task: Task, editor: Sink, controller: InputSessionController): Result {
        editor.text = ""
        controller.start(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT },
            InputLanguage.CHINESE, PrivacyConfiguration(learningEnabled = false))
        var actions = 0
        var pages = 0
        var switches = 0
        var deletes = 0
        fun press(command: InputCommand) {
            actions++
            controller.handle(command)
            check(controller.state.engineDescriptor != null && controller.state.commitFailure == null)
        }
        fun type(code: String) = code.forEach { press(InputCommand.Text(it.toString())) }
        fun choose(): Boolean {
            repeat(3) { page ->
                val snapshot = controller.state.snapshot
                val index = snapshot.candidates.indexOfFirst { it.text == task.target }
                if (index >= 0) {
                    press(InputCommand.SelectCandidate(index))
                    return true
                }
                if (!snapshot.hasNextPage || page == 2) return false
                pages++
                press(InputCommand.ChangeCandidatePage(PageDirection.NEXT))
            }
            return false
        }
        type(task.code)
        val first = controller.state.snapshot.candidates
        val rank = first.indexOfFirst { it.text == task.target } + 1
        val direct = choose()
        if (!direct && task.repair.isNotEmpty()) {
            val shared = task.code.commonPrefixWith(task.repair).length
            deletes = task.code.length - shared
            repeat(deletes) { press(InputCommand.Backspace) }
            type(task.repair.drop(shared))
            choose()
        }
        if (task.suffix.isNotEmpty() && editor.text == task.target) {
            // Switching back commits the exact English spelling, without an extra separator.
            controller.switchLanguage()
            check(controller.state.language == InputLanguage.ENGLISH)
            type(task.suffix)
            controller.switchLanguage()
            check(controller.state.language == InputLanguage.CHINESE)
            switches = 2
            actions += switches
        }
        val complete = editor.text == task.target + task.suffix && !controller.state.snapshot.isComposing
        return Result(complete, listOf(task.id, rank, if (first.isEmpty()) 1 else 0, pages, switches, deletes,
            if (direct) 1 else 0, if (complete) 1 else 0, actions, task.target.length + task.suffix.length).joinToString(","))
    }

    private class Sink : EditorConnection {
        var text = ""
        override fun setComposingText(text: String) = Unit
        override fun finishComposingText() = Unit
        override fun commitText(text: String): Boolean { this.text += text; return true }
        override fun deleteBeforeCursor() { text = text.dropLast(1) }
        override fun performEditorAction(actionId: Int) = false
        override fun sendEnterKey() = Unit
    }

    private object NoPersonalData : PersonalizationStore {
        override fun suggestionsFor(prefix: String, language: InputLanguage, limit: Int) = emptyList<PersonalSuggestion>()
        override fun learn(shortcut: String, value: String, language: InputLanguage, learningAllowed: Boolean) =
            error("Unexpected learning")
        override fun recordUse(id: String, learningAllowed: Boolean) = error("Unexpected usage")
    }
}
