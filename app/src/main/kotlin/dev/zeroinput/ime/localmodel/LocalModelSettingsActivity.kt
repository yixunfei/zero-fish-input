package dev.zeroinput.ime.localmodel

import android.icu.text.CompactDecimalFormat
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.Button
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.R as MaterialR
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import java.text.NumberFormat

class LocalModelSettingsActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var list: LinearLayout
    private lateinit var checkButton: Button
    private var observer: AutoCloseable? = null
    private var usageObserver: AutoCloseable? = null
    private var verification: AutoCloseable? = null
    private var confirmation: androidx.appcompat.app.AlertDialog? = null
    private var download: LocalModelTransfer? = null
    private var keepAwakeFor: LocalModelTransfer? = null
    private var foreground = false
    private var downloadingId: String? = null
    private var downloadedBytes = 0L
    private val retries = mutableMapOf<String, LocalModelStore.Retry>()
    private val downloadFeedback = mutableMapOf<String, Int>()
    private var revision = 0L
    private var progressView: LinearProgressIndicator? = null
    private var progressLabel: TextView? = null

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun modelSwitch() = MaterialSwitch(this).apply {
        minHeight = dp(56)
        textSize = 16f
        switchPadding = dp(12)
    }

    private fun outlineButton() = MaterialButton(this, null, MaterialR.attr.materialButtonOutlinedStyle)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.local_model_settings)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        content.addView(TextView(this).apply { setText(R.string.local_model_intro) })
        content.addView(modelSwitch().apply {
            setText(R.string.local_model_enable_ai)
            isChecked = graph.settings.localAiEnabled
            setOnCheckedChangeListener { _, enabled ->
                graph.settings.localAiEnabled = enabled
                if (!enabled) graph.localModels.cancelChat()
            }
        })
        val speech = LocalModelCatalog.entries.single { it.release.id == LocalModelCatalog.DICTATION_ID }
        content.addView(TextView(this).apply {
            text = if (speech.openForDownloads) {
                val size = getString(R.string.local_model_size_mb, speech.release.downloadBytes / 1e6)
                getString(R.string.local_model_dictation_notice, size)
            } else getString(R.string.local_dictation_not_offered)
        })
        content.addView(modelSwitch().apply {
            setText(R.string.local_model_enable_dictation)
            isEnabled = speech.openForDownloads
            isChecked = graph.settings.localDictationEnabled
            setOnCheckedChangeListener { _, enabled ->
                graph.settings.localDictationEnabled = enabled
                if (!enabled) graph.localModels.worker.cancel(LocalModelCatalog.DICTATION_ID)
            }
        })
        checkButton = outlineButton().apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            setText(R.string.local_model_check)
            setOnClickListener { checkInstalledModels() }
        }
        content.addView(checkButton)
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
        usageObserver = graph.localModels.worker.observeUsage { runOnUiThread { if (usageObserver != null) render() } }
        graph.localModels.refresh()
        render()
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        updateScreenPolicy()
    }

    override fun onPause() {
        foreground = false
        updateScreenPolicy()
        super.onPause()
    }

    private fun updateScreenPolicy() {
        if (foreground && keepAwakeFor === download && download?.isStopped() == false) {
            window.addFlags(FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onStop() {
        confirmation?.dismiss()
        revision++
        verification?.close()
        verification = null
        usageObserver?.close()
        usageObserver = null
        graph.localModels.discard(retries.values)
        retries.clear()
        downloadFeedback.clear()
        download?.cancel()
        download = null
        keepAwakeFor = null
        downloadingId = null
        observer?.close()
        observer = null
        super.onStop()
    }

    private fun render() {
        list.removeAllViews()
        progressLabel = null
        progressView = null
        val removals = graph.localModels.removalStates
        val available = download == null && LocalModels.Removal.REMOVING !in removals.values && verification == null
        checkButton.isEnabled = available
        checkButton.setText(if (verification == null) R.string.local_model_check else R.string.local_model_checking)
        val inUse = graph.localModels.worker.activeModelId()
        LocalModelCatalog.entries.forEach { entry ->
            val release = entry.release
            val state = graph.localModels.status(release.id)
            val installed = state?.release
            val damaged = state?.failedCheck == true
            val update = installed != null && installed.fingerprint != release.fingerprint && entry.openForDownloads
            list.addView(View(this).apply {
                setBackgroundColor(MaterialColors.getColor(list, MaterialR.attr.colorOutlineVariant, 0x44808080))
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)).apply { setMargins(0, dp(16), 0, dp(14)) })
            list.addView(TextView(this).apply {
                text = entry.name
                textSize = 19f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            list.addView(TextView(this).apply {
                text = modelListSummary(entry)
                setPadding(0, dp(4), 0, dp(4))
            })
            list.addView(TextView(this).apply {
                val status = when {
                    downloadingId == release.id -> getString(R.string.local_model_connecting)
                    removals[release.id] == LocalModels.Removal.REMOVING -> getString(R.string.local_model_removing)
                    state == null -> getString(R.string.local_model_checking)
                    damaged -> getString(R.string.local_model_damaged)
                    inUse == release.id -> getString(R.string.local_model_in_use)
                    update -> getString(R.string.local_model_update_available)
                    installed != null -> getString(R.string.local_model_installed)
                    entry.openForDownloads -> getString(R.string.local_model_available)
                    else -> getString(R.string.local_model_source_pending)
                }
                text = status
                if (damaged || installed != null || downloadingId == release.id) {
                    setTextColor(MaterialColors.getColor(this, if (damaged) MaterialR.attr.colorError
                        else MaterialR.attr.colorPrimary, currentTextColor))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                if (downloadingId == release.id) progressLabel = this
            })
            if (downloadingId == release.id) {
                val bar = LinearProgressIndicator(this)
                progressView = bar
                list.addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
                updateProgress(release)
            }
            val actions = ModelActions(this)
            actions.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.local_model_view_details)
                contentDescription = getString(R.string.local_model_view_details_named, entry.name)
                setOnClickListener { showDetails(entry) }
            })
            actions.addView(android.widget.Space(this), LayoutParams(0, 1, 1f))
            downloadFeedback[release.id]?.let { message ->
                list.addView(TextView(this).apply { setText(message) })
            }
            if (removals[release.id] == LocalModels.Removal.FAILED) {
                list.addView(TextView(this).apply { setText(R.string.local_model_remove_failed) })
            }
            val retained = retries[release.id]?.bytes ?: 0L
            if (retained > 0 && downloadingId != release.id) {
                list.addView(TextView(this).apply { text = resumeMessage(release, retained) })
            }
            when {
                downloadingId == release.id -> actions.addView(outlineButton().apply {
                    setText(R.string.cancel)
                    contentDescription = getString(R.string.local_model_cancel_named, entry.name)
                    isEnabled = download?.isStopped() == false
                    setOnClickListener {
                        discard(release.id)
                        download?.cancel()
                        keepAwakeFor = null
                        updateScreenPolicy()
                        isEnabled = false
                    }
                })
                else -> {
                    if (state != null && entry.openForDownloads && (installed == null || update || damaged)) {
                        addDownloadButton(actions, entry, update, available, retained > 0)
                    }
                    if (installed != null || damaged) actions.addView(outlineButton().apply {
                        setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorError, currentTextColor))
                        setText(R.string.local_model_remove)
                        contentDescription = getString(R.string.local_model_remove_named, entry.name)
                        isEnabled = available
                        setOnClickListener { confirmRemoval(entry) }
                    })
                }
            }
            list.addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }

    private fun updateProgress(release: LocalModelRelease) {
        val percent = (downloadedBytes * 100 / release.downloadBytes).toInt()
        progressLabel?.text = downloadProgressLabel(release, downloadedBytes)
        progressView?.progress = percent
    }

    private fun checkInstalledModels() {
        val token = ++revision
        verification = graph.localModels.verifyInstalled {
            runOnUiThread {
                if (revision != token) return@runOnUiThread
                verification = null
                render()
                val feedback = when {
                    LocalModelCatalog.entries.any { graph.localModels.status(it.release.id)?.failedCheck == true } ->
                        R.string.local_model_damaged
                    LocalModelCatalog.entries.none { graph.localModels.isInstalled(it.release.id) } ->
                        R.string.local_model_none_installed
                    else -> R.string.local_model_check_passed
                }
                Toast.makeText(this, feedback, Toast.LENGTH_SHORT).show()
            }
        }
        if (verification == null) Toast.makeText(this, R.string.local_model_check_busy, Toast.LENGTH_SHORT).show()
        render()
    }

    private fun discard(id: String) {
        retries.remove(id)?.let { graph.localModels.discard(listOf(it)) }
        downloadFeedback.remove(id)
    }

    private fun resumeMessage(release: LocalModelRelease, retained: Long): String {
        val format = bytesFormat()
        return getString(R.string.local_model_resume_notice, format.format(retained),
            format.format(release.downloadBytes - retained))
    }

    private fun addDownloadButton(actions: LinearLayout, entry: LocalModelEntry, update: Boolean, available: Boolean,
        resume: Boolean) {
        actions.addView(MaterialButton(this).apply {
            val (title, label) = when {
                resume -> R.string.local_model_resume to R.string.local_model_resume_named
                update -> R.string.local_model_update to R.string.local_model_update_named
                else -> R.string.local_model_download to R.string.local_model_download_named
            }
            setText(title)
            contentDescription = getString(label, entry.name)
            isEnabled = available
            setOnClickListener { confirmDownload(entry) }
        })
        if (resume) actions.addView(outlineButton().apply {
            setText(R.string.local_model_discard)
            contentDescription = getString(R.string.local_model_discard_named, entry.name)
            isEnabled = available
            setOnClickListener { discard(entry.release.id); render() }
        })
    }

    private fun showDetails(entry: LocalModelEntry) {
        val release = entry.release
        val bytes = bytesFormat()
        val parameters = CompactDecimalFormat.getInstance(resources.configuration.locales[0],
            CompactDecimalFormat.CompactStyle.SHORT).apply { maximumFractionDigits = 2 }
        val (format, languages) = when (release.format) {
            LocalModelFormat.GGUF_Q4_K_M -> R.string.local_model_format_gguf to R.string.local_model_languages_text
            LocalModelFormat.SENSE_VOICE_INT8 -> R.string.local_model_format_onnx to R.string.local_model_languages_speech
        }
        val message = buildString {
            appendLine(getString(R.string.local_model_catalog_description, purpose(entry), parameters.format(entry.parameterCount),
                getString(format), getString(languages)))
            ramAdvice(entry)?.let { appendLine(it) }
            if (entry.chat != null) appendLine(getString(R.string.local_model_stego_unavailable))
            appendLine()
            appendLine(storageDetails(release, bytes))
            graph.localModels.installedRelease(release.id)?.takeIf { it.fingerprint != release.fingerprint }?.let {
                appendLine(getString(R.string.local_model_current_storage, bytes.format(it.installedBytes)))
            }
            entry.source?.let { appendLine(sourceDetails(entry, it)) }
            appendLine(getString(R.string.local_model_card, entry.modelCard))
            appendLine(getString(R.string.local_model_release_fingerprint, release.fingerprint))
            appendLine()
            appendLine(getString(R.string.local_model_catalog_files))
            append(release.files.mapIndexed { index, file ->
                getString(R.string.local_model_catalog_file, index + 1, file.name, bytes.format(file.bytes), file.sha256)
            }.joinToString("\n\n"))
        }
        confirmation?.dismiss()
        confirmation = MaterialAlertDialogBuilder(this).setTitle(entry.name).setMessage(message)
            .setPositiveButton(R.string.local_model_details_close, null).show()
    }

    private fun confirmDownload(entry: LocalModelEntry) {
        val source = entry.source ?: return
        val terms = runCatching {
            assets.open("licenses/LICENSES/${source.license.assetFile}").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
            .getOrElse { Toast.makeText(this, R.string.local_model_download_failed, Toast.LENGTH_SHORT).show(); return }
        val format = bytesFormat()
        val release = entry.release
        val installed = graph.localModels.installedRelease(release.id)
        val retained = retries[release.id]?.bytes ?: 0L
        val message = buildString {
            appendLine(purpose(entry))
            ramAdvice(entry)?.let { appendLine(it) }
            appendLine(storageDetails(release, format))
            if (retained > 0) {
                appendLine(resumeMessage(release, retained))
            } else if (installed != null) {
                appendLine(getString(R.string.local_model_upgrade_storage, format.format(release.installedBytes)))
            }
            append(sourceDetails(entry, source))
        }
        confirmation?.dismiss()
        val builder = MaterialAlertDialogBuilder(this)
        val keepAwake = MaterialCheckBox(builder.context).apply {
            setText(R.string.local_model_keep_awake)
            isChecked = false
            isSaveEnabled = false
            filterTouchesWhenObscured = true
            minHeight = dp(48)
        }
        confirmation = builder
            .setTitle(getString(R.string.local_model_download_question, entry.name))
            .setView(downloadConsent(keepAwake, "$message\n\n$terms"))
            .setNegativeButton(if (retained > 0) R.string.local_model_discard else R.string.cancel) { _, _ ->
                if (retained > 0) { discard(release.id); render() }
            }
            .setPositiveButton(if (retained > 0) R.string.local_model_accept_resume else R.string.local_model_accept_download) { _, _ ->
                if (foreground && observer != null && (retries[release.id]?.bytes ?: 0L) == retained) {
                    startDownload(entry, keepAwake.isChecked)
                }
            }
            .show().also { dialog -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true }
    }

    // Keep the option and long license in one scrolling region, including on short landscape screens.
    private fun downloadConsent(option: MaterialCheckBox, message: String) = ScrollView(option.context).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(8))
            addView(option, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(TextView(context).apply {
                id = android.R.id.message
                textSize = 16f
                text = message
                setPadding(0, dp(8), 0, 0)
            })
        })
    }

    private fun bytesFormat() = NumberFormat.getIntegerInstance(resources.configuration.locales[0])

    private fun storageDetails(release: LocalModelRelease, format: NumberFormat) = getString(
        R.string.local_model_catalog_storage, format.format(release.downloadBytes), format.format(release.installedBytes),
    )

    private fun sourceDetails(entry: LocalModelEntry, source: LocalModelSource) = buildString {
        val host = source.url(entry.release.files.first()).host
        append(getString(R.string.local_model_catalog_source, source.license.displayName, "$host/${source.repository}",
            source.revision))
        entry.upstreamWeights.let { weights ->
            append('\n')
            append(getString(R.string.local_model_catalog_upstream_weights, weights.repository, weights.revision))
        }
    }

    internal fun downloadRow(release: LocalModelRelease): LocalModelStore.Retry {
        check(observer != null)
        return retries.getOrPut(release.id) { LocalModelStore.Retry(release) }
    }

    private fun startDownload(entry: LocalModelEntry, keepAwake: Boolean) {
        val token = ++revision
        var nextUpdate = 0L
        val retry = downloadRow(entry.release)
        val retained = retry.bytes
        download = graph.localModels.install(retry, progress = { bytes ->
            val now = SystemClock.elapsedRealtime()
            if (now >= nextUpdate || bytes == entry.release.downloadBytes) {
                nextUpdate = now + 350
                runOnUiThread {
                    if (revision == token && !retry.revoked) {
                        downloadedBytes = bytes
                        updateProgress(entry.release)
                    }
                }
            }
        }, completed = { status ->
            runOnUiThread {
                if (revision != token) return@runOnUiThread
                download = null
                keepAwakeFor = null
                updateScreenPolicy()
                downloadingId = null
                if (retry.bytes == 0L) retries.remove(entry.release.id)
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
            keepAwakeFor = download.takeIf { keepAwake }
            updateScreenPolicy()
            downloadFeedback.remove(entry.release.id)
            downloadedBytes = retained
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
                if (!foreground || observer == null || LocalModels.Removal.REMOVING in graph.localModels.removalStates.values) {
                    return@setPositiveButton
                }
                discard(entry.release.id)
                val settings = graph.settings
                val main = android.os.Handler(mainLooper)
                graph.localModels.remove(entry.release.id) { removed ->
                    if (removed) main.post {
                        settings.keyboardModel.forget(entry.release.id)
                        settings.assistantModel.forget(entry.release.id)
                    }
                }
            }.show()
    }
}

private fun android.content.Context.purpose(entry: LocalModelEntry) = getString(
    if (entry.chat == null) R.string.local_model_purpose_speech else R.string.local_model_purpose_text,
)

private fun android.content.Context.ramAdvice(entry: LocalModelEntry) =
    entry.recommendedRamGb?.let { getString(R.string.local_model_recommended_ram, it) }

internal fun android.content.Context.modelListSummary(entry: LocalModelEntry): String = buildString {
    val bytes = entry.release.downloadBytes
    val size = if (bytes < 1_000_000_000L) getString(R.string.local_model_size_mb, bytes / 1e6)
        else getString(R.string.local_model_size_gb, bytes / 1e9)
    append(getString(R.string.local_model_details, purpose(entry), size))
    ramAdvice(entry)?.let { append('\n').append(it) }
}

/** Bytes are cumulative across the ordered files. Only publication makes a model available. */
internal fun android.content.Context.downloadProgressLabel(release: LocalModelRelease, received: Long): String {
    val total = release.downloadBytes
    require(received in 0..total)
    if (received == 0L) return getString(R.string.local_model_connecting)
    if (received == total) return getString(R.string.local_model_verifying_download)
    val percent = (received * 100 / total).toInt()
    val progress = getString(R.string.local_model_download_progress, percent, received / 1e6, total / 1e6)
    if (release.files.size == 1) return progress
    var end = 0L
    val index = release.files.indexOfFirst {
        end += it.bytes
        received <= end
    }
    return getString(R.string.local_model_file_progress, index + 1, release.files.size, progress)
}

/** Keep every action reachable when repair and deletion are both available or labels grow. */
private class ModelActions(context: android.content.Context) : LinearLayout(context) {
    init { gravity = android.view.Gravity.CENTER_VERTICAL }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        var needed = 0
        for (index in 0 until childCount) {
            val button = getChildAt(index) as? Button ?: continue
            button.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
            needed += button.measuredWidth
        }
        orientation = if (needed > available) VERTICAL else HORIZONTAL
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
