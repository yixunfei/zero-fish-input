package dev.zeroinput.ime.settings

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.BuildConfig
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage

internal fun showAboutDialog(context: Activity) {
    if (context.isFinishing || context.isDestroyed) return
    fun isCurrent(source: android.content.DialogInterface): Boolean =
        (source as? AlertDialog)?.isShowing == true && !context.isFinishing && !context.isDestroyed
    val links = listOf(
        R.string.trust_releases to "releases",
        R.string.trust_feedback to "issues",
        R.string.trust_private_report to "security/advisories/new",
        R.string.trust_security to "blob/main/SECURITY.md",
        R.string.trust_license to "blob/main/LICENSE",
    )
    val labels = links.map { context.getString(it.first) }.toTypedArray()
    MaterialAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.trust_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))
        .setMessage(R.string.trust_summary)
        .setNegativeButton(android.R.string.ok, null)
        .setPositiveButton(R.string.trust_links) { about, _ ->
            if (!isCurrent(about)) return@setPositiveButton
            MaterialAlertDialogBuilder(context).setTitle(R.string.trust_links)
                .setItems(labels) { picker, index ->
                    if (!isCurrent(picker)) return@setItems
                    val uri = "https://github.com/yixunfei/zero-fish-input/${links[index].second}".toUri()
                    context.launchSystemPage(showError = {
                        Toast.makeText(context, R.string.trust_no_browser, Toast.LENGTH_SHORT).show()
                    }) {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                }.create().showUntilPaused(context)
        }.create().showUntilPaused(context)
}

private fun AlertDialog.showUntilPaused(owner: Activity) {
    val application = owner.application
    val observer = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(activity: Activity) { if (activity === owner) dismiss() }
        override fun onActivityDestroyed(activity: Activity) { if (activity === owner) dismiss() }
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
    }
    setOnDismissListener { application.unregisterActivityLifecycleCallbacks(observer) }
    show()
    application.registerActivityLifecycleCallbacks(observer)
}
