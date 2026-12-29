package dev.zeroinput.ime.clipboardguard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

class ClipboardGuardSettingsActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private lateinit var screen: ClipboardGuardSettingsView
    private var observer: AutoCloseable? = null
    private var foreground = AtomicBoolean(false)
    private var focused = AtomicBoolean(false)
    private var automaticChecked = false
    private var checking: AtomicBoolean? = null
    private var approval: AlertDialog? = null
    private var displayedRevision = -1L
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }
    private val overlayPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = ClipboardGuardSettingsView(this)
        setContentView(screen)
        screen.onBack = ::finish
        screen.onOptions = ::changeOptions
        screen.onNotificationPermission = ::requestNotificationPermission
        screen.onClear = ::inspectCurrent
        screen.onRetry = { graph.clipboardGuard.retryMonitoring() }
        screen.onOverlayPermission = { explainOverlayPermission(displayedRevision) }
        screen.onOverlayPreview = {
            val owner = WeakReference(this)
            graph.clipboardGuard.previewOverlay { shown ->
                owner.get()?.takeIf { it.foreground.get() && !shown }?.let {
                    Toast.makeText(it, R.string.clipboard_guard_overlay_unavailable, Toast.LENGTH_LONG).show()
                }
            }
        }
        observer = graph.clipboardGuard.observe { render() }
    }

    override fun onResume() {
        super.onResume()
        foreground = AtomicBoolean(true)
        render()
    }

    override fun onPause() {
        foreground.set(false)
        approval?.dismiss()
        approval = null
        focused.set(false)
        automaticChecked = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || !foreground.get()) {
            focused.set(false)
            automaticChecked = false
            return
        }
        if (!focused.get()) focused = AtomicBoolean(true)
        protectCurrentIfAutomatic()
    }

    override fun onDestroy() {
        observer?.close()
        observer = null
        super.onDestroy()
    }

    private fun changeOptions(next: ClipboardGuardOptions) {
        if (!foreground.get() || isFinishing || isDestroyed) return
        val (previous, expected) = graph.clipboardGuardPreferences.snapshot()
        if (displayedRevision != expected) return settingsChanged()
        if (next.overlayReminder && !previous.overlayReminder) {
            render()
            explainOverlayPermission(expected)
        } else if (next.clearMode == ClipboardClearMode.AUTOMATIC && previous.clearMode != next.clearMode) {
            render()
            showApproval(MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clipboard_guard_clear_automatic)
                .setMessage(if (previous.foregroundImport) R.string.import_disable_for_automatic else R.string.clipboard_guard_automatic_warning)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clipboard_guard_enable_automatic) { owner, _ ->
                    if (canApprove(owner)) applyOptions(next.copy(foregroundImport = false), expected)
                }
                .create())
        } else applyOptions(next, expected)
    }

    private fun showApproval(value: AlertDialog) {
        if (!foreground.get() || isFinishing || isDestroyed) return
        approval?.dismiss()
        approval = value
        value.setOnDismissListener { if (approval === value) approval = null }
        value.show()
        value.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun canApprove(owner: android.content.DialogInterface): Boolean {
        val current = approval ?: return false
        if (current !== owner || !current.isShowing || !foreground.get() || isFinishing || isDestroyed) return false
        approval = null
        return true
    }

    private fun settingsChanged() {
        render()
        Toast.makeText(this, R.string.clipboard_guard_settings_changed, Toast.LENGTH_SHORT).show()
    }

    private fun explainOverlayPermission(expected: Long) {
        val granted = Settings.canDrawOverlays(this)
        showApproval(MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clipboard_guard_overlay_permission_title)
            .setMessage(R.string.clipboard_guard_overlay_permission_reason)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(if (granted) R.string.clipboard_guard_overlay_enable else R.string.clipboard_guard_overlay_continue) { owner, _ ->
                if (!canApprove(owner)) return@setPositiveButton
                if (!graph.clipboardGuardPreferences.enableOverlayIfCurrent(expected)) return@setPositiveButton settingsChanged()
                render()
                if (!granted) {
                    launchSystemPage(showError = {
                        Toast.makeText(this, R.string.clipboard_guard_overlay_unavailable, Toast.LENGTH_LONG).show()
                    }) {
                        overlayPermission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
                    }
                }
            }
            .create())
    }

    private fun inspectCurrent() {
        if (checking === focused || !focused.get() || !foreground.get() || !window.decorView.hasWindowFocus()) return
        val active = focused
        checking = active
        val owner = WeakReference(this)
        graph.clipboardGuard.inspectCurrent(active::get, { result ->
            owner.get()?.let { activity ->
                if (activity.checking !== active) return@let
                activity.checking = null
                if (active.get() && activity.window.decorView.hasWindowFocus() && !activity.isFinishing && !activity.isDestroyed) {
                    activity.showInspection(result)
                }
            }
        })
    }

    private fun showInspection(result: ClipboardInspection) {
        val message = when (result) {
            ClipboardInspection.Busy -> R.string.clipboard_guard_inspection_busy
            ClipboardInspection.Expired -> R.string.clipboard_guard_expired
            is ClipboardInspection.Completed -> {
                result.state.ticket?.let { ticket ->
                    startActivity(Intent(this, ClipboardClearActivity::class.java)
                        .putExtra(ClipboardClearActivity.EXTRA_TICKET, ticket.id))
                    return
                }
                result.state.statusText()
            }
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun applyOptions(next: ClipboardGuardOptions, expected: Long) {
        val requestPermission = next.notificationReminder && !graph.clipboardGuardPreferences.options.notificationReminder
        if (!graph.clipboardGuardPreferences.replaceIfCurrent(expected, next)) return settingsChanged()
        automaticChecked = false
        render()
        if (requestPermission && !ClipboardGuardNotifications(this).allowed()) requestNotificationPermission()
    }

    private fun requestNotificationPermission() {
        if (!graph.clipboardGuardPreferences.options.notificationReminder) return
        launchSystemPage {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    private fun render() {
        if (!::screen.isInitialized || isFinishing || isDestroyed) return
        val (options, revision) = graph.clipboardGuardPreferences.snapshot()
        displayedRevision = revision
        screen.render(options, graph.clipboardGuard.state,
            ClipboardGuardNotifications(this).allowed(), Settings.canDrawOverlays(this))
        protectCurrentIfAutomatic()
    }

    private fun protectCurrentIfAutomatic() {
        if (!foreground.get() || !focused.get() || checking === focused || automaticChecked || isFinishing) return
        val options = graph.clipboardGuardPreferences.options
        if (!options.listening || options.clearMode != ClipboardClearMode.AUTOMATIC ||
            graph.clipboardGuard.state.options != options) return
        val active = focused
        automaticChecked = graph.clipboardGuard.inspectCurrent(active::get, {}, automatic = true)
    }
}
