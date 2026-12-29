package dev.zeroinput.ime.clipboard

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ime.R
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.ui.ClipboardCopyUi
import dev.zeroinput.ime.ui.SecureClipboardItemUi
import dev.zeroinput.ime.ui.SecureClipboardPanelView
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class ClipboardCopyPanelTest {
    @Test fun dispatchedCopyOffersCloseAndVerificationInsteadOfCancellation() = Device.onMain {
        val context = ContextThemeWrapper(Device.context, R.style.Theme_ZeroInput)
        val panel = SecureClipboardPanelView(context)
        var closes = 0
        panel.onCopyConfirmationCancelled = { closes++ }
        panel.renderCopyConfirmation(ClipboardCopyUi.ConfirmSave)
        val cancel = descendants(panel).filterIsInstance<MaterialButton>().last()
        assertEquals(context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_copy_cancel), cancel.text.toString())
        panel.renderCopyConfirmation(ClipboardCopyUi.Saving)
        val close = descendants(panel).filterIsInstance<MaterialButton>().single()
        assertEquals(context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_copy_close), close.text.toString())
        assertTrue(descendants(panel).filterIsInstance<TextView>().any {
            it.text.contains(context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_copy_verify))
        })
        cancel.performClick()
        close.performClick()
        assertEquals(1, closes)
    }

    @Test fun onlyCurrentButtonsCanSelectCopyOrConfirmAfterPanelChanges() = Device.onMain {
        val panel = SecureClipboardPanelView(ContextThemeWrapper(Device.context, R.style.Theme_ZeroInput))
        val actions = mutableListOf<String>()
        panel.onItemSelected = { actions += it }
        panel.onCopySelectionRequested = { actions += "copy" }
        panel.onCopyConfirmationAction = { actions += "save" }
        panel.onPasteConfirmed = { actions += "paste" }
        panel.onPasteCancelled = { actions += "cancel" }
        fun buttons() = descendants(panel).filterIsInstance<MaterialButton>()
        val items = listOf(SecureClipboardItemUi("row", "Public row"))
        panel.render(true, items)
        panel.renderCopyAvailable(true)
        val initial = buttons()
        panel.renderCopyAvailable(false)
        initial.first().performClick()
        panel.renderCopyAvailable(true)
        panel.renderCopyConfirmation(ClipboardCopyUi.Review(4, false))
        val review = buttons().first()
        panel.renderCopyConfirmation(ClipboardCopyUi.Authenticating)
        panel.renderCopyConfirmation(ClipboardCopyUi.ConfirmSave)
        review.performClick()
        buttons().first().performClick()
        panel.renderCopyConfirmation(null)
        panel.renderPasteConfirmation(true)
        val previous = buttons()
        panel.renderPasteConfirmation(false)
        panel.renderPasteConfirmation(true)
        previous.forEach { it.performClick() }
        buttons().first().performClick()
        panel.renderPasteConfirmation(false)
        initial.forEach { it.performClick() }
        buttons().first().performClick()
        buttons().last().performClick()
        assertEquals(listOf("save", "paste", "copy", "row"), actions)
    }

    @Test fun failedListIsDistinctFromEmptyAndCannotOfferOldRows() = Device.onMain {
        val context = ContextThemeWrapper(Device.context, R.style.Theme_ZeroInput)
        val panel = SecureClipboardPanelView(context)
        val failure = context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_load_failed)
        val empty = context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_empty)
        val items = listOf(SecureClipboardItemUi("fixture", "public row"))
        val reload = context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_reload)
        val manage = context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_open_management)
        var reloads = 0
        var opened = 0
        panel.onReloadRequested = { reloads++; panel.render(true, emptyList(), loading = true) }
        panel.onManageRequested = { opened++ }
        panel.render(true, items, failed = true)
        fun texts() = descendants(panel).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(failure in texts())
        assertFalse(empty in texts())
        assertFalse("public row" in texts())
        panel.renderPasteConfirmation(true)
        panel.renderPasteConfirmation(false)
        assertTrue(failure in texts())
        val buttons = descendants(panel).filterIsInstance<MaterialButton>()
        assertTrue(buttons.single { it.text == manage }.performClick())
        assertTrue(buttons.single { it.text == reload }.performClick())
        assertEquals(1, opened)
        assertEquals(1, reloads)
        assertFalse(reload in texts())
        assertFalse("public row" in texts())
        panel.render(false, emptyList(), failed = true)
        assertFalse(failure in texts())
        panel.render(true, emptyList())
        assertTrue(empty in texts())
        panel.render(true, items)
        assertTrue("public row" in texts())
    }

    @Test fun failureMessageFitsSmallPortraitAndLandscapeInBothThemesAndLanguages() = Device.onMain {
        for (night in listOf(false, true)) for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
            for ((width, height) in listOf(320 to 220, 800 to 180)) {
                val configuration = Configuration(Device.context.resources.configuration).apply {
                    setLocale(locale)
                    fontScale = 1.3f
                    orientation = if (width > height * 2) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    uiMode = Configuration.UI_MODE_TYPE_NORMAL or
                        if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val context = ContextThemeWrapper(Device.context.createConfigurationContext(configuration), R.style.Theme_ZeroInput)
                val panel = SecureClipboardPanelView(context)
                panel.render(true, emptyList(), failed = true)
                val density = panel.resources.displayMetrics.density
                panel.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                val message = descendants(panel).filterIsInstance<TextView>().single {
                    it.text == context.getString(dev.zeroinput.ime.ui.R.string.secure_clipboard_load_failed)
                }
                assertTrue("Failure message must not clip", message.layout.height <= message.height - message.compoundPaddingTop - message.compoundPaddingBottom)
                saveFixture(panel, "clipboard-failure-${locale.language}-$night-$width.png")
            }
        }
    }

    @Test
    fun copyActionStaysAtTopAndFitsSmallLandscapeAndLargePanelsInBothThemesAndLanguages() = Device.onMain {
        for (night in listOf(false, true)) for (locale in listOf(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
            for ((width, height) in listOf(320 to 220, 800 to 180, 411 to 280)) {
                val configuration = Configuration(Device.context.resources.configuration).apply {
                    setLocale(locale)
                    fontScale = 1.3f
                    uiMode = Configuration.UI_MODE_TYPE_NORMAL or
                        if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                }
                val context = ContextThemeWrapper(Device.context.createConfigurationContext(configuration), R.style.Theme_ZeroInput)
                val panel = SecureClipboardPanelView(context)
                var copies = 0
                panel.onCopySelectionRequested = { copies++ }
                panel.render(false, emptyList())
                panel.renderCopyAvailable(true)
                val density = panel.resources.displayMetrics.density
                panel.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                val copy = descendants(panel).filterIsInstance<MaterialButton>().first()
                assertTrue(copy.top >= 0 && copy.bottom <= panel.height)
                assertTrue(copy.height >= (48 * density).toInt())
                for (line in 0 until copy.layout.lineCount) {
                    assertEquals(0, copy.layout.getEllipsisCount(line))
                    assertTrue(copy.layout.getLineWidth(line) <= copy.width - copy.compoundPaddingLeft - copy.compoundPaddingRight)
                }
                copy.performClick()
                assertEquals(1, copies)
                panel.renderCopyAvailable(false)
                assertFalse(copy.isEnabled)
                panel.renderCopyAvailable(true)
                if (width == 320) saveFixture(panel, "copy-panel-${locale.language}-$night.png")
                panel.renderPasteConfirmation(true)
                panel.measure(View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.EXACTLY))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                val commands = descendants(panel).filterIsInstance<MaterialButton>()
                assertEquals(2, commands.size)
                commands.forEach { assertTrue(it.height >= (48 * density).toInt()) }
                if (width == 320) saveFixture(panel, "paste-panel-${locale.language}-$night.png")
            }
        }
    }

    private fun saveFixture(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.setBackgroundColor(view.context.getColor(R.color.zero_surface))
            descendants(view).forEach { it.viewTreeObserver.dispatchOnPreDraw() }
            view.draw(Canvas(bitmap))
            File(checkNotNull(Device.context.getExternalFilesDir(null)), name).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
