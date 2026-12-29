package dev.zeroinput.ime.ai

import android.app.Application
import dev.zeroinput.ai.api.AiSkill
import dev.zeroinput.ai.api.AiSkillLibrary
import dev.zeroinput.ime.R
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiSkillPageStateTest {
    @Test fun uncertainWriteOnlySettlesAsSavedWhenTheEntireReloadedLibraryMatches() {
        fun item(id: String = "a", name: String = "Public", description: String = "Fixture",
            instructions: String = "Text", tools: List<String> = listOf("files/read")) =
            AiSkill(id, name, description, instructions, tools)
        val expected = AiSkillLibrary(skills = listOf(item()))
        fun checkReload(matches: Boolean, vararg skills: AiSkill) {
            val actual = AiSkillLibrary(2, skills.toList())
            val results = mutableListOf<Result<AiSkillLibrary>>()
            val session = AiLibrarySession<AiSkillLibrary>(Executor { it.run() }, AiDataGeneration(), { it(); true }) {
                results += it
            }
            var writes = 0
            session.write(1, expected, { actual }, { _, _, _ -> writes++; error("Uncertain write") },
                { it.revision }, ::sameSkillContent)
            assertEquals(1, writes)
            assertEquals(matches, results.single().isSuccess)
            session.close()
        }
        checkReload(true, item())
        checkReload(false)
        checkReload(false, item(id = "b"))
        checkReload(false, item(name = "Other"))
        checkReload(false, item(description = ""))
        checkReload(false, item(instructions = "Edited"))
        checkReload(false, item(tools = emptyList()))
        checkReload(false, item(), item(id = "b"))
    }

    @Test fun importFailureSurvivesLibrarySuccessInEitherOrder() {
        for (libraryFirst in listOf(false, true)) {
            val state = AiSkillPageState()
            val read = state.startImport(Executor { it.run() })
            if (libraryFirst) {
                state.library = AiSkillPageState.Library.READY
                assertEquals(R.string.ai_library_loading, state.status)
                assertFalse(state.canEdit)
            }
            assertTrue(state.completeImport(read, success = false))
            assertEquals(R.string.ai_skill_import_failed, state.status)
            state.library = AiSkillPageState.Library.READY
            assertEquals(R.string.ai_skill_import_failed, state.status)
            assertTrue(state.canEdit)
            state.clearImportError()
            assertNull(state.status)
        }
    }

    @Test fun successfulImportWaitsForTheLibraryAndDoesNotHideItsRetry() {
        val state = AiSkillPageState()
        val read = state.startImport(Executor { it.run() })
        state.library = AiSkillPageState.Library.FAILED
        assertTrue(state.completeImport(read, success = true))
        assertEquals(R.string.ai_library_failed, state.status)
        assertFalse(state.canEdit)
        state.library = AiSkillPageState.Library.LOADING
        assertEquals(R.string.ai_library_loading, state.status)
        state.library = AiSkillPageState.Library.READY
        assertTrue(state.canEdit)
        assertNull(state.status)
    }

    @Test fun revocationDetachesBeforeBlockedCloseAndIgnoresLateCompletion() {
        val state = AiSkillPageState()
        state.library = AiSkillPageState.Library.READY
        val cancellation = ArrayDeque<Runnable>()
        val first = state.startImport(Executor { cancellation.addLast(it) })
        val closing = CountDownLatch(1)
        val release = CountDownLatch(1)
        first.signal.setOnCancelListener {
            closing.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        state.cancelImport(timedOut = true)
        assertFalse(first.live())
        assertTrue(state.canEdit)
        assertEquals(R.string.ai_skill_import_failed, state.status)
        assertFalse(first.signal.isCanceled)
        val worker = Thread(cancellation.single()).apply { start() }
        try {
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            val second = state.startImport(Executor { throw RejectedExecutionException() })
            assertFalse(state.completeImport(first, success = true))
            assertEquals(R.string.ai_library_loading, state.status)
            state.cancelImport(timedOut = false)
            assertFalse(second.live())
            assertFalse(state.completeImport(second, success = false))
            assertNull(state.status)
        } finally {
            release.countDown()
            worker.join(5_000)
        }
        assertFalse(worker.isAlive)
    }
}
