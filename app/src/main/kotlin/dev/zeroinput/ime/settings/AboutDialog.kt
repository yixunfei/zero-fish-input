package dev.zeroinput.ime.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.BuildConfig
import dev.zeroinput.ime.R

internal fun showAboutDialog(context: Context) {
    val links = listOf(
        R.string.trust_releases to "releases",
        R.string.trust_feedback to "issues",
        R.string.trust_security to "blob/main/SECURITY.md",
        R.string.trust_license to "blob/main/LICENSE",
    )
    val labels = links.map { context.getString(it.first) }.toTypedArray()
    MaterialAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.trust_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        .setMessage(R.string.trust_summary)
        .setNegativeButton(android.R.string.ok, null)
        .setPositiveButton(R.string.trust_links) { _, _ ->
            MaterialAlertDialogBuilder(context).setTitle(R.string.trust_links)
                .setItems(labels) { _, index ->
                    val uri = "https://github.com/yixunfei/zero-fish-input/${links[index].second}".toUri()
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.trust_no_browser, Toast.LENGTH_SHORT).show()
                    }
                }.show()
        }.show()
}
