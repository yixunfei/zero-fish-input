package dev.zeroinput.ime.localmodel

import dev.zeroinput.ime.download.GitHubRoute
import dev.zeroinput.ime.download.GitHubRoutePicker
import android.content.Context
import android.content.Intent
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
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
    companion object {
        private const val VOICE_INPUT = "dev.zeroinput.ime.VOICE_INPUT"

        internal fun voiceInput(context: Context) =
            Intent(context, LocalModelSettingsActivity::class.java).putExtra(VOICE_INPUT, true)
    }

    private val voice by lazy { intent.getBooleanExtra(VOICE_INPUT, false) }
    private val entries by lazy {
        if (voice) LocalModelCatalog.speech
        else LocalModelCatalog.entries.filter { it.chat != null }.sortedBy { it.release.downloadBytes }
    }
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var enableSwitch: MaterialSwitch
    private var pendingSpeech: LocalModelEntry? = null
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
        title = getString(if (voice) R.string.local_dictation_settings else R.string.local_model_settings)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val inset = (20 * resources.displayMetrics.density).toInt()
            setPadding(inset, dp(4), inset, inset)
        }
        enableSwitch = modelSwitch().apply {
            setText(if (voice) R.string.local_model_enable_dictation else R.string.local_model_enable_ai)
            isChecked = if (voice) graph.settings.localDictationEnabled else graph.settings.localAiEnabled
            setOnCheckedChangeListener { _, enabled ->
                if (voice) {
                    graph.settings.localDictationEnabled = enabled
                    if (!enabled) graph.localModels.worker.cancel(SpeechModels.installation(graph.settings.dictationModelId))
                } else {
                    graph.settings.localAiEnabled = enabled
                    if (!enabled) graph.localModels.cancelChat()
                }
            }
        }
        content.addView(enableSwitch)
        content.addView(TextView(this).apply {
            setText(if (voice) R.string.local_model_dictation_notice else R.string.local_model_intro)
            textSize = 15f
        })
        checkButton = outlineButton().apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) }
            setOnClickListener { checkInstalledModels() }
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list)
        content.addView(checkButton)
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
            addView(MaterialToolbar(context).apply {
                title = this@LocalModelSettingsActivity.title
                setNavigationIcon(R.drawable.ic_arrow_back)
                navigationContentDescription = getString(R.string.navigate_up)
                setNavigationOnClickListener { finish() }
            }, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
            addView(ScrollView(context).apply {
                isFillViewport = true
                addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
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
        offerPendingSpeech()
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
        pendingSpeech = null
        confirmation?.dismiss()
        confirmation = null
        revision++
        verification?.close()
        verification = null
        usageObserver?.close()
        usageObserver = null
        observer?.close()
        observer = null
        graph.localModels.discard(retries.values)
        retries.clear()
        downloadFeedback.clear()
        download?.cancel()
        download = null
        keepAwakeFor = null
        downloadingId = null
        super.onStop()
    }

    private fun render() {
        list.removeAllViews()
        progressLabel = null
        progressView = null
        val removals = graph.localModels.removalStates
        val available = download == null && LocalModels.Removal.REMOVING !in removals.values && verification == null
        checkButton.isEnabled = available
        checkButton.setText(when {
            verification != null -> R.string.local_model_checking
            voice -> R.string.voice_input_check
            else -> R.string.local_model_check
        })
        val inUse = graph.localModels.worker.activeModelId()
        if (voice) showSpeechChoices(available)
        entries.forEach { entry ->
            addModelRow(entry, available, inUse, removals)
        }
    }

    private fun showSpeechChoices(available: Boolean) {
        val installed = entries.filter { graph.localModels.isInstalled(it.release.id) }
        list.addView(TextView(this).apply {
            setPadding(0, dp(20), 0, dp(4))
            setText(if (installed.isEmpty()) R.string.voice_input_download else R.string.local_model_choose_speech)
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        if (installed.isEmpty()) return
        val selected = graph.settings.dictationModelId
        val group = android.widget.RadioGroup(this)
        val choices = installed.flatMap { entry ->
            if (entry.release.id == LocalModelCatalog.DICTATION_ID) {
                listOf(entry.release.id to entry, SpeechModels.ONNX to entry)
            } else listOf(entry.release.id to entry)
        }
        choices.forEach { (modelId, entry) ->
            val installation = entry.release.id
            val name = when (modelId) {
                SpeechModels.ONNX -> getString(R.string.voice_sherpa_onnx)
                LocalModelCatalog.DICTATION_ID -> getString(R.string.voice_original_onnx)
                else -> entry.name
            }
            val choice = com.google.android.material.radiobutton.MaterialRadioButton(this).apply {
                id = View.generateViewId()
                text = getString(R.string.local_model_speech_option, name, purpose(entry))
                minHeight = dp(48)
                isEnabled = available && graph.localModels.isInstalled(installation)
                isSaveEnabled = false
                setOnClickListener {
                    if (!this@LocalModelSettingsActivity.foreground || !graph.localModels.isInstalled(installation)) {
                        render()
                        return@setOnClickListener
                    }
                    selectSpeech(modelId)
                }
            }
            group.addView(choice, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            if (modelId == selected && graph.localModels.isInstalled(installation)) group.check(choice.id)
        }
        list.addView(group)
    }

    private fun selectSpeech(modelId: String) {
        val previous = graph.settings.dictationModelId
        if (modelId == previous) return
        graph.settings.dictationModelId = modelId
        graph.localModels.worker.cancel(SpeechModels.installation(previous))
    }

    private fun offerPendingSpeech() {
        val entry = pendingSpeech ?: return
        if (!foreground || observer == null || isFinishing || isDestroyed || confirmation?.isShowing == true) return
        pendingSpeech = null
        val id = entry.release.id
        fun installed() = graph.localModels.isInstalled(id) && graph.localModels.installedRelease(id) == entry.release
        if (!installed()) return
        val settings = graph.settings
        val previous = settings.dictationModelId
        val enabled = settings.localDictationEnabled
        // Reinstalling the shared SenseVoice files must preserve the user's chosen reader.
        val selected = SpeechModels.installation(previous) == id
        if (selected && enabled) {
            Toast.makeText(this, getString(R.string.voice_model_ready, entry.name), Toast.LENGTH_SHORT).show()
            return
        }
        val token = revision
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.voice_download_complete, entry.name))
            .setMessage(if (enabled) R.string.voice_switch_question else R.string.voice_enable_question)
            .setNegativeButton(R.string.voice_not_now, null)
            .setPositiveButton(R.string.voice_use_now, null)
            .show()
        confirmation = dialog
        val accept = dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
        accept.filterTouchesWhenObscured = true
        accept.setOnClickListener {
            if (confirmation !== dialog || !dialog.isShowing) return@setOnClickListener
            dialog.dismiss()
            if (!foreground || isFinishing || isDestroyed || revision != token || !installed() ||
                settings.dictationModelId != previous || settings.localDictationEnabled != enabled) return@setOnClickListener
            if (!selected) selectSpeech(id)
            if (!enabled) settings.localDictationEnabled = true
            enableSwitch.isChecked = true
            render()
        }
    }

    private fun addModelRow(entry: LocalModelEntry, available: Boolean, inUse: String?,
        removals: Map<String, LocalModels.Removal>) {
        val release = entry.release
        val state = graph.localModels.status(release.id)
        val installed = state?.release
        val damaged = state?.failedCheck == true
        val cleanupFailed = state?.cleanup == LocalModelStore.Cleanup.FAILED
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
                cleanupFailed -> getString(R.string.local_model_cleanup_failed)
                state.cleanup == LocalModelStore.Cleanup.WAITING_FOR_READERS -> getString(R.string.local_model_cleanup_waiting)
                damaged -> getString(R.string.local_model_damaged)
                inUse == release.id -> getString(R.string.local_model_in_use)
                update -> getString(R.string.local_model_update_available)
                installed != null -> getString(R.string.local_model_installed)
                entry.openForDownloads -> getString(R.string.local_model_available)
                else -> getString(R.string.local_model_source_pending)
            }
            text = status
            if (damaged || cleanupFailed || installed != null || downloadingId == release.id) {
                setTextColor(MaterialColors.getColor(this, if (damaged || cleanupFailed) MaterialR.attr.colorError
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
        if (!cleanupFailed && removals[release.id] == LocalModels.Removal.FAILED) {
            list.addView(TextView(this).apply { setText(R.string.local_model_remove_failed) })
        }
        addStagingCleanup(actions, entry, available, state?.stagingCleanupFailed == true)
        val retained = retries[release.id]?.bytes ?: 0L
        if (retained > 0 && downloadingId != release.id) {
            list.addView(TextView(this).apply { text = resumeMessage(release, retained) })
        }
        when {
            downloadingId == release.id -> actions.addView(outlineButton().apply {
                setText(R.string.cancel)
                contentDescription = getString(R.string.local_model_cancel_named, entry.name)
                isEnabled = download?.isStopped() == false && !graph.localModels.stagingCleanupRunning(release.id)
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
                if (installed != null || damaged || cleanupFailed) actions.addView(outlineButton().apply {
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

    private fun updateProgress(release: LocalModelRelease) {
        val percent = (downloadedBytes * 100 / release.downloadBytes).toInt()
        progressLabel?.text = downloadProgressLabel(release, downloadedBytes)
        progressView?.progress = percent
    }

    private fun checkInstalledModels() {
        val token = ++revision
        verification = graph.localModels.verifyInstalled(entries.map { it.release.id }) {
            runOnUiThread {
                if (revision != token) return@runOnUiThread
                verification = null
                render()
                val feedback = when {
                    entries.any { graph.localModels.status(it.release.id)?.failedCheck == true } ->
                        R.string.local_model_damaged
                    entries.none { graph.localModels.isInstalled(it.release.id) } ->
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
        downloadFeedback.remove(id)
        retries.remove(id)?.let { graph.localModels.discard(listOf(it)) }
    }

    private fun addStagingCleanup(actions: LinearLayout, entry: LocalModelEntry, available: Boolean, failed: Boolean) {
        val modelId = entry.release.id
        val models = graph.localModels
        if (models.stagingCleanupRunning(modelId)) {
            list.addView(TextView(this).apply { setText(R.string.local_model_staging_cleaning) })
        } else if (failed) {
            list.addView(TextView(this).apply {
                setText(R.string.local_model_staging_failed)
                setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorError, currentTextColor))
            })
            actions.addView(outlineButton().apply {
                setText(R.string.local_model_staging_retry)
                contentDescription = getString(R.string.local_model_staging_retry_named, entry.name)
                isEnabled = available
                setOnClickListener {
                    if (this@LocalModelSettingsActivity.foreground && observer != null) models.retryStagingCleanup(modelId)
                }
            })
        }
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
            LocalModelFormat.TINY_ASR -> R.string.voice_tiny_format to R.string.local_model_languages_zh
            LocalModelFormat.VOX_MNN -> R.string.voice_vox_format to R.string.local_model_languages_zh
            LocalModelFormat.SHERPA_NCNN -> R.string.local_model_format_ncnn to
                if (release.id == NcnnModels.ZH) R.string.local_model_languages_zh else R.string.local_model_languages_bilingual
            LocalModelFormat.SENSE_VOICE_INT8 -> R.string.local_model_format_onnx to R.string.local_model_languages_speech
        }
        val message = buildString {
            if (entry.parameterCount != null) {
                appendLine(getString(R.string.local_model_catalog_description, purpose(entry), parameters.format(entry.parameterCount),
                    getString(format), getString(languages)))
            } else {
                appendLine(getString(R.string.local_model_speech_description, purpose(entry), getString(format), getString(languages)))
            }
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
        confirmation?.setOnDismissListener { offerPendingSpeech() }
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
        val picker = GitHubRoutePicker(builder.context).apply {
            if (source.directOnly) visibility = View.GONE
        }
        val keepAwake = MaterialCheckBox(builder.context).apply {
            setText(R.string.local_model_keep_awake)
            isChecked = false
            isSaveEnabled = false
            filterTouchesWhenObscured = true
            minHeight = dp(48)
        }
        confirmation = builder
            .setTitle(getString(R.string.local_model_download_question, entry.name))
            .setView(picker.withMessage("$message\n\n$terms", keepAwake))
            .setNegativeButton(if (retained > 0) R.string.local_model_discard else R.string.cancel) { _, _ ->
                if (retained > 0) { discard(release.id); render() }
            }
            .setPositiveButton(if (retained > 0) R.string.local_model_accept_resume else R.string.local_model_accept_download) { _, _ ->
                if (foreground && observer != null && (retries[release.id]?.bytes ?: 0L) == retained) {
                    startDownload(entry, keepAwake.isChecked, picker.route)
                }
            }
            .show().also { dialog -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true }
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
        check(observer != null && entries.any { it.release == release })
        return retries.getOrPut(release.id) { LocalModelStore.Retry(release) }
    }

    private fun startDownload(entry: LocalModelEntry, keepAwake: Boolean, route: GitHubRoute) {
        val token = ++revision
        var nextUpdate = 0L
        val retry = downloadRow(entry.release)
        val retained = retry.bytes
        download = graph.localModels.install(retry, route, progress = { bytes ->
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
                finishDownload(retry, status)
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

    internal fun finishDownload(retry: LocalModelStore.Retry, status: LocalModels.InstallResult) {
        val id = retry.release.id
        val current = retries[id] === retry && !retry.revoked
        if (current && retry.bytes == 0L) retries.remove(id)
        val message = when (status) {
            LocalModels.InstallResult.INSTALLED -> null
            LocalModels.InstallResult.CANCELLED -> R.string.local_model_download_cancelled
            LocalModels.InstallResult.NO_SPACE -> R.string.local_model_no_space
            LocalModels.InstallResult.TIMED_OUT -> R.string.local_model_download_timed_out
            LocalModels.InstallResult.SOURCE_UNAVAILABLE -> R.string.local_model_source_unavailable
            LocalModels.InstallResult.VERIFICATION_FAILED -> R.string.local_model_verification_failed
            LocalModels.InstallResult.FAILED -> R.string.local_model_download_failed
        }
        if (message != null) downloadFeedback[id] = message else downloadFeedback.remove(id)
        render()
        if (voice && current && status == LocalModels.InstallResult.INSTALLED) {
            pendingSpeech = entries.singleOrNull { it.release == retry.release }
            offerPendingSpeech()
        }
    }

    private fun confirmRemoval(entry: LocalModelEntry) {
        confirmation?.dismiss()
        confirmation = MaterialAlertDialogBuilder(this)
            .setMessage(if (entry.release.id == LocalModelCatalog.DICTATION_ID) getString(R.string.voice_remove_shared)
                else getString(R.string.local_model_remove_question, entry.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.local_model_remove) { _, _ ->
                if (!foreground || observer == null || LocalModels.Removal.REMOVING in graph.localModels.removalStates.values) {
                    return@setPositiveButton
                }
                discard(entry.release.id)
                val settings = graph.settings
                val main = android.os.Handler(mainLooper)
                val models = graph.localModels
                models.remove(entry.release.id) { removed ->
                    // A cleanup error can leave files behind after the model has already been unpublished.
                    if (removed || models.status(entry.release.id)?.cleanup == LocalModelStore.Cleanup.FAILED) main.post {
                        settings.keyboardModel.forget(entry.release.id)
                        settings.assistantModel.forget(entry.release.id)
                    }
                }
            }.show()
    }
}

internal fun android.content.Context.purpose(entry: LocalModelEntry) = getString(when (entry.release.id) {
    NcnnModels.ZH, SpeechModels.TINY, SpeechModels.VOX -> R.string.local_model_purpose_zh
    NcnnModels.BILINGUAL -> R.string.local_model_purpose_bilingual
    LocalModelCatalog.DICTATION_ID -> R.string.local_model_purpose_speech
    else -> R.string.local_model_purpose_text
})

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
