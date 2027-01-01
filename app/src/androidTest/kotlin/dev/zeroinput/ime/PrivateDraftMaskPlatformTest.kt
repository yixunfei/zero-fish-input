package dev.zeroinput.ime

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.zeroinput.engine.api.ChineseInputOptions
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.input.PrivateDraftInput
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.ime.ui.PrivateDraftAction
import dev.zeroinput.ime.ui.R as UiR
import dev.zeroinput.security.AuthenticationGrant
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PrivateDraftMaskPlatformTest {
    @Test fun repeatedSubtypeAfterAppendReportsOneSaveWithoutSubmittingOrReplayingIt() {
        val graph = (Device.context.applicationContext as ZeroInputApplication).graph
        val settings = graph.settings
        val vault = graph.secureClipboard
        assumeTrue(!settings.privateDraftEnabled && vault.count() == 0)
        val clipboardEnabled = settings.secureClipboardEnabled
        val saveCopy = settings.savePrivateDraftOnSubmit
        fun grant() = AuthenticationGrant.afterSuccessfulSystemAuthentication()
        val receipts = ArrayBlockingQueue<Runnable>(1)
        val handler = object : Handler(Looper.getMainLooper()) {
            override fun sendMessageAtTime(msg: Message, uptimeMillis: Long): Boolean {
                val callback = msg.callback
                if (callback != null && Thread.currentThread().name == "zeroinput-private-draft")
                    return receipts.offer(callback)
                return super.sendMessageAtTime(msg, uptimeMillis)
            }
        }
        var refreshes = 0
        var commits = 0
        val notices = mutableListOf<Int>()
        val input = PrivateDraftInput({ graph }, handler, { it.isPrivateDraftOpen },
            { { commits++; CommitTextResult.ACCEPTED } }, { refreshes++ }, { notices.add(it) })
        var savedId: String? = null
        try {
            ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
                scenario.onActivity { activity ->
                    assertTrue(settings.setPrivateDraftEnabled(true, grant()))
                    settings.savePrivateDraftOnSubmit = true
                    val panel = activity.keyboard
                    panel.onPrivateDraftVisibilityChanged = { if (!it) input.hide() }
                    panel.openPrivateDraft()
                    input.open(panel, InputLanguage.ENGLISH, ChineseInputOptions())
                    input.type(KeyboardAction.LiteralText("public receipt fixture"))
                    input.finish(PrivateDraftAction.SAVE_AND_SUBMIT)
                }
                val receipt = requireNotNull(receipts.poll(10, TimeUnit.SECONDS))
                savedId = vault.summaries().single().id
                scenario.onActivity { activity ->
                    repeat(2) {
                        assertTrue(input.retainOnRepeatedSubtype(activity.keyboard))
                        input.finish(PrivateDraftAction.SAVE_AND_SUBMIT)
                    }
                    receipt.run()
                    receipt.run()
                    assertEquals(0, commits)
                    assertEquals(1, refreshes)
                    assertEquals(listOf(R.string.private_draft_saved_only), notices)
                    assertFalse(activity.keyboard.isPrivateDraftOpen)
                }
                assertEquals(1, vault.count())
            }
        } finally {
            Device.onMain {
                input.close()
                if (settings.privateDraftEnabled) settings.setPrivateDraftEnabled(false, grant())
                settings.savePrivateDraftOnSubmit = saveCopy
                settings.secureClipboardEnabled = clipboardEnabled
            }
            savedId?.let { vault.remove(it, grant()) }
        }
    }

    @Test fun blankDraftShowsWhyItCannotFinishWithoutChangingThePreview() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val graph = (Device.context.applicationContext as ZeroInputApplication).graph
                val view = activity.keyboard
                val notice = view.context.getString(UiR.string.private_draft_blank)
                val submit = view.context.getString(UiR.string.private_draft_submit_only)
                val input = PrivateDraftInput({ graph }, Handler(Looper.getMainLooper()), { true }, { null }, {}, {})
                try {
                    view.openPrivateDraft()
                    input.open(view, InputLanguage.ENGLISH, ChineseInputOptions())
                    input.type(KeyboardAction.LiteralText(" \n"))
                    assertTrue(notice in labels(view) && "••" in labels(view))
                    assertFalse(submit in labels(view))
                    input.toggleVisibility()
                    assertTrue(notice in labels(view) && " \n" in labels(view))
                    input.type(KeyboardAction.LiteralText("a"))
                    assertFalse(notice in labels(view))
                    assertTrue(submit in labels(view))
                    input.type(KeyboardAction.Backspace)
                    assertTrue(notice in labels(view))
                    input.type(KeyboardAction.Backspace)
                    input.type(KeyboardAction.Backspace)
                    assertFalse(notice in labels(view))
                } finally { input.close(); view.release() }
            }
        }
    }

    @Test fun oneAndTwoCharacterDraftsAreFullyMaskedUntilExplicitlyRevealed() {
        ActivityScenario.launch<KeyboardPreviewFixtureActivity>(Intent(Device.context, KeyboardPreviewFixtureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).use { scenario ->
            scenario.onActivity { activity ->
                val graph = (Device.context.applicationContext as ZeroInputApplication).graph
                val view = activity.keyboard
                val input = PrivateDraftInput({ graph }, Handler(Looper.getMainLooper()), { true }, { null }, {}, {})
                try {
                    view.openPrivateDraft(); input.open(view, InputLanguage.ENGLISH, ChineseInputOptions())
                    for (piece in listOf("甲", "乙", "🌏")) {
                        input.type(KeyboardAction.LiteralText(piece))
                        assertFalse(labels(view).any { piece in it })
                    }
                    assertTrue(labels(view).contains("••••"))
                    input.toggleVisibility()
                    assertTrue(labels(view).contains("甲乙🌏"))
                    input.toggleVisibility()
                    assertFalse(labels(view).any { "甲乙" in it })
                    input.hide(); input.open(view, InputLanguage.ENGLISH, ChineseInputOptions())
                    input.type(KeyboardAction.LiteralText("丙"))
                    assertFalse(labels(view).any { "丙" in it })
                } finally { input.close(); view.release() }
            }
        }
    }
    private fun nodes(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { nodes(view.getChildAt(it)) } else emptyList()
    private fun labels(view: View) = nodes(view).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
}
