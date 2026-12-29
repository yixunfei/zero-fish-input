package dev.zeroinput.ime

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.core.CommitRecoveryAction
import dev.zeroinput.ime.core.CommitTextResult
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.settings.KeyboardThemeContext
import dev.zeroinput.ime.testing.KeyboardPreviewFixtureActivity
import dev.zeroinput.ime.ui.KeyboardTheme
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.ime.ui.R as UiR
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class TypingSurfaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val frequent = listOf(UiR.string.expression_smileys, UiR.string.handwriting_open,
        UiR.string.reconvert_last_word, UiR.string.secure_clipboard_open, UiR.string.keyboard_tools)

    private lateinit var fixture: KeyboardPreviewFixtureActivity

    @Before fun attachWindow() {
        fixture = instrumentation.startActivitySync(Intent(instrumentation.targetContext,
            KeyboardPreviewFixtureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as KeyboardPreviewFixtureActivity
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync { fixture.keyboard.release() }
    }

    @After fun closeWindow() {
        instrumentation.runOnMainSync { fixture.finish() }
    }

    @Test fun warningFitsEnglishAndChineseInBothOrientations() {
        for (width in listOf(320, 360, 411)) for (night in listOf(true, false)) {
            for (landscape in listOf(true, false)) keyboard(width, night, landscape) { panel, layout ->
                for (second in listOf(24, 25, 29)) {
                    panel.renderDictationProgress(second)
                    layout()
                    val expected = if (second == 24) panel.context.getString(UiR.string.dictation_elapsed_description, 24)
                        else panel.context.getString(UiR.string.dictation_release_now)
                    val view = panel.descendants.filterIsInstance<TextView>().single { it.text == expected }
                    val lines = checkNotNull(view.layout)
                    check(lines.lineCount > 0 && lines.getLineEnd(lines.lineCount - 1) == expected.length)
                    check(lines.height <= view.height) { "Status height $width $night $landscape $second" }
                    check((0 until lines.lineCount).all { lines.getEllipsisCount(it) == 0 &&
                        lines.getLineMax(it) <= lines.width + 1 })
                }
            }
        }
    }

    @Test fun compareExistingToolbarWithTestOnlyFrequentToolsOrder() {
        for (width in listOf(320, 360, 411)) for (prototype in listOf(false, true)) {
            keyboard(width, night = false, landscape = false) { panel, layout ->
                val state = InputSessionState(canReconvert = true)
                panel.renderSession(state)
                layout()
                val row = panel.descendants.single {
                    it.contentDescription == panel.context.getString(UiR.string.keyboard_tools) &&
                        it.parent?.parent is HorizontalScrollView
                }.parent as ViewGroup
                val viewport = row.parent as HorizontalScrollView
                fun button(label: Int) = row.children.single { it.contentDescription == panel.context.getString(label) }
                val shortcuts = frequent.map(::button)
                // Rearrange only this isolated view. The product order and visibility rules stay intact.
                fun arrange() {
                    if (prototype) {
                        shortcuts.forEach { it.visibility = View.VISIBLE }
                        (shortcuts + row.children.filterNot { it in shortcuts }.toList()).forEach(row::bringChildToFront)
                    }
                    layout()
                }
                arrange()
                val visible = shortcuts.count { it.visibility == View.VISIBLE && it.width > 0 && it.right <= viewport.width }
                instrumentation.sendStatus(0, Bundle().apply { putInt("visible_${width}_$prototype", visible) })
                if (prototype) check(visible == shortcuts.size)
                var reselected = 0
                var reads = 0
                panel.onReconvertRequested = { reselected++ }
                panel.onSecureClipboardSelected = { reads++ }
                for ((i, tool) in shortcuts.take(4).withIndex()) {
                    arrange()
                    if (tool.visibility != View.VISIBLE) {
                        check(button(UiR.string.keyboard_tools).performClick())
                        layout()
                    }
                    viewport.scrollTo(tool.left, 0)
                    check(tool.visibility == View.VISIBLE && tool.width > 0 && tool.performClick())
                    when (i) {
                        0 -> check(panel.expressionRevision != null)
                        1 -> check(panel.isHandwritingOpen)
                        2 -> check(reselected == 1)
                        3 -> check(panel.isSecureClipboardOpen && reads == 0)
                    }
                    repeat(2) { if (panel.canNavigateBack) panel.navigateBack() }
                    check(!panel.isSecureClipboardOpen && reads == 0)
                }
                var retry = 0
                panel.onCommitRecoveryRequested = { _, action -> if (action == CommitRecoveryAction.RETRY) retry++ }
                panel.renderSession(state.copy(commitFailure = CommitTextResult.REJECTED))
                layout()
                val action = panel.descendants.single {
                    it.contentDescription == panel.context.getString(UiR.string.commit_retry_description)
                }
                check(action.width > 0 && action.performClick() && retry == 1)
            }
        }
    }

    private fun keyboard(width: Int, night: Boolean, landscape: Boolean,
        block: (ZeroInputView, () -> Unit) -> Unit) {
        val target = instrumentation.targetContext
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                val config = Configuration(target.resources.configuration).apply {
                    setLocale(if (night) Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE)
                    uiMode = Configuration.UI_MODE_TYPE_NORMAL or
                        if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    fontScale = 1.5f
                    orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    screenWidthDp = if (landscape) width * 2 else width
                    screenHeightDp = if (landscape) width else width * 2
                }
                val context = KeyboardThemeContext.create(target.createConfigurationContext(config), KeyboardTheme.CLASSIC)
                val density = context.resources.displayMetrics.density
                val panel = ZeroInputView(context)
                fixture.setContentView(panel)
                fun layout() {
                    panel.measure(View.MeasureSpec.makeMeasureSpec((density * config.screenWidthDp).toInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec((density * config.screenHeightDp).toInt(), View.MeasureSpec.AT_MOST))
                    panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                }
                try {
                    layout()
                    block(panel, ::layout)
                } finally {
                    panel.release()
                    (panel.parent as? ViewGroup)?.removeView(panel)
                }
            }
        }
        checkNotNull(result).getOrThrow()
    }
}
