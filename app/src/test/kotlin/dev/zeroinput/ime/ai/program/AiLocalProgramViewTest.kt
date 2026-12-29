package dev.zeroinput.ime.ai.program

import android.app.Application
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import dev.zeroinput.ime.R
import dev.zeroinput.program.LocalProgram
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class AiLocalProgramViewTest {
    @Test fun rejectedInsertionsAndReplacementsKeepTheLimitNoticeUntilAnActualEdit() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_ZeroInput)
        val panel = AiLocalProgramView(context)
        panel.bind({}, {}, {}, {}, { panel.show(null) })
        panel.controls(enabled = true, busy = false)
        val status = panel.findViewById<TextView>(R.id.ai_local_status)
        for ((id, limit) in listOf(R.id.ai_local_source to LocalProgram.MAX_SOURCE_BYTES,
                R.id.ai_local_parameters to LocalProgram.MAX_DATA_BYTES)) {
            val field = panel.findViewById<EditText>(id)
            field.setText("abc")
            for ((start, end) in listOf(1 to 1, 0 to 3)) {
                field.text.replace(start, end, "x".repeat(limit + 1))
                assertEquals("abc", field.text.toString())
                assertEquals(View.VISIBLE, status.visibility)
                assertEquals(context.getText(R.string.ai_local_input_size), status.text)
            }
            field.text.replace(0, 3, "abc")
            assertEquals(View.VISIBLE, status.visibility)
            field.text.replace(0, 3, "xyz")
            assertEquals(View.GONE, status.visibility)
        }
    }
}
