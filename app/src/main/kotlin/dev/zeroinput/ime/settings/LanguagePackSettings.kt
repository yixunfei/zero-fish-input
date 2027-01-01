package dev.zeroinput.ime.settings

import android.view.inputmethod.InputMethodSubtype
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.AppGraph
import dev.zeroinput.ime.input.languageForSubtype
import dev.zeroinput.languagepack.InstalledLanguagePack
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal fun SettingsRepository.selectCompatibleLanguage(
    language: InputLanguage,
    packKey: String?,
    subtype: InputMethodSubtype?,
): Boolean {
    val systemLanguage = languageForSubtype(subtype)
    if (systemLanguage != null && systemLanguage != language) return false
    selectLanguage(language, packKey)
    return true
}

/** The import worker can stop waiting for feedback. Only the application owns the committed scan. */
internal fun AppGraph.refreshAfterLanguagePackImport(pack: InstalledLanguagePack): Boolean = try {
    languagePackExecutor.submit<Boolean> {
        refreshLanguagePacks()
        val registered = installedLanguagePacks().any {
            it.manifest == pack.manifest && it.enabled == pack.enabled
        }
        registered && isLanguagePackDiscoveryComplete() && (!pack.enabled || languagePackRegistry.contains(pack.key))
    }.get(120, TimeUnit.SECONDS)
} catch (_: RejectedExecutionException) {
    false
} catch (_: TimeoutException) {
    false
} catch (failure: ExecutionException) {
    val cause = failure.cause
    if (cause is Error) throw cause
    false
}
