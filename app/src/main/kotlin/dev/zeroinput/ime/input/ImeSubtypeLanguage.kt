package dev.zeroinput.ime.input

import android.view.inputmethod.InputMethodSubtype
import dev.zeroinput.engine.api.InputLanguage
import java.util.Locale

@Suppress("DEPRECATION")
internal fun languageForSubtype(subtype: InputMethodSubtype?): InputLanguage? {
    val values = sequenceOf(subtype?.languageTag.orEmpty(), subtype?.locale.orEmpty())
        .map(String::trim)
        .filter(String::isNotEmpty)
    return values.map { value ->
        value.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
    }.mapNotNull { language ->
        when (language) {
            "en" -> InputLanguage.ENGLISH
            "zh" -> InputLanguage.CHINESE
            else -> null
        }
    }.firstOrNull()
}
