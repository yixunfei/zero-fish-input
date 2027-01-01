package dev.zeroinput.ime.dictionaries

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.languagepack.InstalledPublicDictionary
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DictionaryRenameTest {
    @Test fun aTemporaryWriteFailureKeepsTheFormEditableAndSuccessClosesIt() {
        val page = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = page.get()
        activity.setTheme(R.style.Theme_ZeroInput)
        page.setup()
        val graph = (activity.application as ZeroInputApplication).graph
        var open: (() -> Unit)? = null
        var pending: (() -> Unit)? = null
        var refreshes = 0
        val rows = DictionaryManagementRows(activity, graph, { _, action -> open = action },
            { _, done -> pending = done }, { refreshes++ }, { _, _ -> fail() }, { _, _, _ -> fail() })
        try {
            val item = InstalledPublicDictionary("fixture", "Fixture", "ICE", "1", "a".repeat(64), 1, 1, true)
            rows.downloaded(item, graph.dictionaryEdits.displayed(listOf(item.id)).getValue(item.id))
            checkNotNull(open).invoke()
            val actions = checkNotNull(ShadowDialog.getLatestDialog())
            descendants(checkNotNull(actions.window).decorView).filterIsInstance<TextView>().single {
                it.text.toString() == activity.getString(R.string.dictionary_rename)
            }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = checkNotNull(ShadowDialog.getLatestDialog())
            val field = descendants(checkNotNull(dialog.window).decorView).filterIsInstance<EditText>().single()
            val save = checkNotNull(dialog.findViewById<View>(android.R.id.button1))
            field.setText("工作👩‍💻")
            save.performClick()
            assertNotNull(field.error)
            assertNull(pending)
            field.setText("Name")
            save.performClick()
            assertNotNull(pending)
            rows.setRenameSaving(true)
            assertFalse(field.isEnabled || save.isEnabled)
            pending = null
            rows.setRenameSaving(false)
            rows.renameFailed(conflict = false)
            assertTrue(dialog.isShowing && field.isEnabled && field.text.toString() == "Name")
            assertNotNull(field.error)
            assertEquals(0, refreshes)
            field.setText("New name")
            assertNull(field.error)
            save.performClick()
            checkNotNull(pending).invoke()
            assertFalse(dialog.isShowing)
            assertEquals(1, refreshes)
        } finally {
            rows.close()
            page.pause().stop().destroy()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
