package dev.zeroinput.ime.textstego

import android.view.inputmethod.EditorInfo
import androidx.annotation.StringRes
import dev.zeroinput.ime.R
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.input.isPrivateDraftEditor

@StringRes
internal fun stegoEditorRestriction(info: EditorInfo, privacy: SessionPrivacy, incognito: Boolean): Int? {
    if (incognito || privacy.reason == PrivacyReason.INCOGNITO_MODE) return R.string.stego_incognito
    if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return R.string.stego_editor_opt_out

    return if (isPrivateDraftEditor(info, privacy, incognito)) null else R.string.stego_unsupported_editor
}
