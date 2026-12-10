package dev.zeroinput.ime.localmodel

import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import java.text.NumberFormat

class LocalModelSettingsActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var list: LinearLayout
    private var observer: AutoCloseable? = null
    private var confirmation: androidx.appcompat.app.AlertDialog? = null
    private var download: LocalModelTransfer? = null
    private var downloadingId: String? = null
    private var downloadedBytes = 0L
    private val downloadFeedback = mutableMapOf<String, Int>()
    private var revision = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.local_model_settings)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        content.addView(TextView(this).apply { setText(R.string.local_model_intro) })
        content.addView(SwitchMaterial(this).apply {
            setText(R.string.local_model_enable_ai)
            isChecked = graph.settings.localAiEnabled
            setOnCheckedChangeListener { _, enabled ->
                graph.settings.localAiEnabled = enabled
                if (!enabled) graph.localModels.cancelChat()
            }
        })
        content.addView(SwitchMaterial(this).apply {
            setText(R.string.local_model_enable_dictation)
            isChecked = graph.settings.localDictationEnabled
            setOnCheckedChangeListener { _, enabled ->
                graph.settings.localDictationEnabled = enabled
                if (!enabled) graph.localModels.worker.cancel(LocalModelCatalog.DICTATION_ID)
            }
        })
        content.addView(TextView(this).apply { setText(R.string.local_model_dictation_notice) })
        content.addView(Button(this).apply {
            setText(R.string.local_model_check)
            setOnClickListener { graph.localModels.refresh() }
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    override fun onStart() {
        super.onStart()
        observer = graph.localModels.observe { runOnUiThread { if (observer != null) render() } }
        graph.localModels.refresh()
        render()
    }

    override fun onStop() {
        confirmation?.dismiss()
        revision++
        download?.cancel()
        download = null
        downloadingId = null
        observer?.close()
        observer = null
        super.onStop()
    }

    private fun render() {
        list.removeAllViews()
        val format = NumberFormat.getIntegerInstance()
        LocalModelCatalog.entries.forEach { entry ->
            val release = entry.release
            val installed = graph.localModels.installedRelease(release.id)
            val update = installed != null && installed.fingerprint != release.fingerprint && entry.openForDownloads
            list.addView(TextView(this).apply { text = entry.name; textSize = 19f })
            list.addView(TextView(this).apply {
                val purpose = if (entry.chat == null) R.string.local_model_purpose_speech else R.string.local_model_purpose_text
                val status = when {
                    downloadingId == release.id -> getString(R.string.local_model_download_progress,
                        (downloadedBytes * 100 / release.downloadBytes).coerceIn(0, 100).toInt())
                    update -> getString(R.string.local_model_update_available)
                    installed != null -> getString(R.string.local_model_installed)
                    entry.openForDownloads -> getString(R.string.local_model_available)
                    else -> getString(R.string.local_model_source_pending)
                }
                text = getString(R.string.local_model_details, getString(purpose), format.format(release.downloadBytes), status)
            })
            downloadFeedback[release.id]?.let { message ->
                list.addView(TextView(this).apply { setText(message) })
            }
            when {
                downloadingId == release.id -> list.addView(Button(this).apply {
                    setText(R.string.cancel)
                    contentDescription = getString(R.string.local_model_cancel_named, entry.name)
                    isEnabled = download?.isStopped() == false
                    setOnClickListener { download?.cancel(); isEnabled = false }
                })
                else -> {
                    if (entry.openForDownloads && (installed == null || update)) addDownloadButton(entry, update)
                    if (installed != null) list.addView(Button(this).apply {
                        setText(R.string.local_model_remove)
                        contentDescription = getString(R.string.local_model_remove_named, entry.name)
                        isEnabled = download == null
                        setOnClickListener { confirmRemoval(entry) }
                    })
                }
            }
        }
    }

    private fun addDownloadButton(entry: LocalModelEntry, update: Boolean) = list.addView(Button(this).apply {
        setText(if (update) R.string.local_model_update else R.string.local_model_download)
        contentDescription = getString(if (update) R.string.local_model_update_named else R.string.local_model_download_named, entry.name)
        isEnabled = download == null
        setOnClickListener { confirmDownload(entry) }
    })

    private fun confirmDownload(entry: LocalModelEntry) {
        val source = entry.source ?: return
        val (name, file) = when (source.license) {
            LocalModelLicense.FUN_ASR_1_1 -> "FunASR Model Open Source License 1.1" to "FunASR-Model-1.1.txt"
            LocalModelLicense.APACHE_2 -> "Apache-2.0" to "Apache-2.0.txt"
            LocalModelLicense.MIT -> "MIT" to "phi-4-mini-MIT.txt"
        }
        val terms = runCatching { assets.open("licenses/LICENSES/$file").bufferedReader(Charsets.UTF_8).use { it.readText() } }
            .getOrElse { Toast.makeText(this, R.string.local_model_download_failed, Toast.LENGTH_SHORT).show(); return }
        val format = NumberFormat.getIntegerInstance()
        val release = entry.release
        val message = getString(R.string.local_model_download_details, format.format(release.downloadBytes),
            format.format(release.installedBytes), name, source.repository, source.revision)
        confirmation?.dismiss()
        confirmation = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.local_model_download_question, entry.name))
            .setMessage("$message\n\n$terms")
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.local_model_accept_download) { _, _ -> if (observer != null) startDownload(entry) }
            .show().also { dialog -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true }
    }

    private fun startDownload(entry: LocalModelEntry) {
        val token = ++revision
        var nextUpdate = 0L
        download = graph.localModels.install(entry.release.id, progress = { bytes ->
            val now = SystemClock.elapsedRealtime()
            if (now >= nextUpdate) {
                nextUpdate = now + 350
                runOnUiThread {
                    if (revision == token) {
                        downloadedBytes = bytes
                        render()
                    }
                }
            }
        }, completed = { status ->
            runOnUiThread {
                if (revision != token) return@runOnUiThread
                download = null
                downloadingId = null
                val message = when (status) {
                    LocalModels.InstallResult.INSTALLED -> null
                    LocalModels.InstallResult.CANCELLED -> R.string.local_model_download_cancelled
                    LocalModels.InstallResult.NO_SPACE -> R.string.local_model_no_space
                    LocalModels.InstallResult.TIMED_OUT -> R.string.local_model_download_timed_out
                    LocalModels.InstallResult.SOURCE_UNAVAILABLE -> R.string.local_model_source_unavailable
                    LocalModels.InstallResult.VERIFICATION_FAILED -> R.string.local_model_verification_failed
                    LocalModels.InstallResult.FAILED -> R.string.local_model_download_failed
                }
                if (message != null) downloadFeedback[entry.release.id] = message
                render()
            }
        })
        if (download != null) {
            downloadFeedback.remove(entry.release.id)
            downloadedBytes = 0
            downloadingId = entry.release.id
            render()
        } else {
            Toast.makeText(this, R.string.local_model_download_busy, Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmRemoval(entry: LocalModelEntry) {
        confirmation?.dismiss()
        confirmation = MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.local_model_remove_question, entry.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.local_model_remove) { _, _ ->
                graph.localModels.remove(entry.release.id) { removed ->
                    if (!removed) runOnUiThread {
                        if (observer != null) Toast.makeText(this, R.string.local_model_remove_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }.show()
    }
}
