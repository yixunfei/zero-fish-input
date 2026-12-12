package dev.zeroinput.ime.settings

import android.content.SharedPreferences
import androidx.core.content.edit

/** Null means no local preference. An empty ID keeps the local route without selecting another service. */
internal class LocalModelPreference(private val preferences: SharedPreferences, private val key: String) {
    var selection: String?
        get() = preferences.getString(key, null)
        set(value) {
            require(value.isNullOrEmpty() || dev.zeroinput.ime.localmodel.ModelId.matches(value))
            preferences.edit { putString(key, value) }
        }

    fun forget(id: String) {
        if (selection == id) selection = ""
    }
}
