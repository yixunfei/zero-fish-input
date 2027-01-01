package dev.zeroinput.ime.dictionaries

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import dev.zeroinput.ime.download.GitHubRoute
import dev.zeroinput.ime.download.GitHubRoutePicker

internal fun confirmOriginalDictionary(context: Context, check: () -> Unit): AlertDialog =
    MaterialAlertDialogBuilder(context)
        .setTitle(R.string.dictionary_redownload)
        .setMessage(R.string.dictionary_check_original_notice)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.dictionary_check_original) { _, _ -> check() }
        .create()

internal fun confirmDictionaryRoute(
    context: Context,
    original: CatalogItem,
    download: (GitHubRoute) -> Unit,
): AlertDialog {
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(original.title)
        .setNegativeButton(android.R.string.cancel, null)
    if (original.canAccelerate) {
        val picker = GitHubRoutePicker(builder.context)
        builder.setView(picker.withMessage(context.getString(R.string.dictionary_redownload_confirm)))
            .setPositiveButton(R.string.dictionary_redownload) { _, _ -> download(picker.route) }
    } else {
        builder.setMessage(R.string.dictionary_direct_only_notice)
            .setPositiveButton(R.string.dictionary_download_direct) { _, _ -> download(GitHubRoute.DIRECT) }
    }
    return builder.create()
}
