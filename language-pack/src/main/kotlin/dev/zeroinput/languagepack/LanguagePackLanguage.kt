package dev.zeroinput.languagepack

import dev.zeroinput.engine.api.InputLanguage
import java.util.IllformedLocaleException
import java.util.Locale

/**
 * Maps BCP-47 language tags to the input languages currently implemented by
 * ZeroInput.  Keeping this mapping in the language-pack module prevents the
 * settings UI and registry from silently making different assumptions about
 * an imported package.
 */
object LanguagePackLanguage {
    fun fromTag(tag: String): InputLanguage? {
        if (tag.length !in 2..255) return null
        val language = try {
            Locale.Builder().setLanguageTag(tag).build().language
        } catch (_: IllformedLocaleException) {
            return null
        }
        // A builder can promote an extended subtag to the primary language.
        if (!tag.substringBefore('-').equals(language, ignoreCase = true)) return null
        return when (language) {
            "zh" -> InputLanguage.CHINESE
            "en" -> InputLanguage.ENGLISH
            else -> null
        }
    }
}
