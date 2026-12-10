package dev.zeroinput.ime.textstego

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.privacy.EditorPrivacyPolicy
import dev.zeroinput.ime.core.privacy.PrivacyConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StegoEditorPolicyTest {
    private val ordinary = InputType.TYPE_CLASS_TEXT
    private val completions = InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
    private val noSuggestions = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val optedOut = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

    @Test fun ordinaryAndFilterEditorsCanUseIsolatedInputWithOrWithoutPredictions() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            InputType.TYPE_TEXT_VARIATION_FILTER)) {
            for (flags in listOf(0, completions, noSuggestions, completions or noSuggestions)) {
                val type = ordinary or variation or flags
                assertNull(restriction(type))
                assertNull(restriction(type, config = PrivacyConfiguration(learningEnabled = false)))
                assertEquals(R.string.stego_editor_opt_out, restriction(type, options = optedOut))
                assertEquals(R.string.stego_incognito, restriction(type, config = PrivacyConfiguration(incognitoMode = true)))
            }
        }
    }

    @Test fun completionAndPredictionFlagsNeverQualifyOtherFields() {
        val types = listOf(InputType.TYPE_NULL, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            ordinary or InputType.TYPE_TEXT_VARIATION_PASSWORD, ordinary or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            ordinary or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, ordinary or InputType.TYPE_TEXT_VARIATION_URI,
            ordinary or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, ordinary or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            ordinary or InputType.TYPE_TEXT_VARIATION_PERSON_NAME, ordinary or 0xfe0)
        for (type in types) for (flags in listOf(0, completions, noSuggestions, completions or noSuggestions)) {
            assertEquals(R.string.stego_unsupported_editor, restriction(type or flags))
            assertEquals(R.string.stego_unsupported_editor,
                restriction(type or flags, config = PrivacyConfiguration(learningEnabled = false)))
        }
    }

    private fun restriction(type: Int, options: Int = 0, config: PrivacyConfiguration = PrivacyConfiguration()): Int? {
        val info = EditorInfo().apply { inputType = type; imeOptions = options }
        return stegoEditorRestriction(info, EditorPrivacyPolicy().evaluate(info, config), config.incognitoMode)
    }
}
