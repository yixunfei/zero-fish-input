package dev.zeroinput.ime.dictionaries

import android.app.Application
import dev.zeroinput.ime.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DictionaryEditorFieldsTest {
    @Test fun rejectedReplacementSurvivesDismissedWarningAndEditsToAnotherField() {
        val fields = DictionaryEditorFields(RuntimeEnvironment.getApplication())
        val text = fields.field(R.string.dictionary_word, 256, "词".repeat(256))
        val reading = fields.field(R.string.dictionary_reading, 1024, "ci")
        text.text.replace(0, 1, "𠮷")
        assertTrue(text.text.toString() == "词".repeat(256))
        assertNotNull(text.error)
        text.error = null
        reading.setText("ci yu")
        assertFalse(fields.canSubmit())
        assertNotNull(text.error)
        text.text.replace(0, 2, "𠮷")
        assertTrue(text.text.toString() == "𠮷" + "词".repeat(254))
        assertNull(text.error)
        assertTrue(fields.canSubmit())
    }
}
