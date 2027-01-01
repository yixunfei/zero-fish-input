package dev.zeroinput.ime.settings

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import dev.zeroinput.ime.R
import dev.zeroinput.ime.launchSystemPage
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.ZeroInputView
import dev.zeroinput.engine.api.Candidate
import dev.zeroinput.engine.api.EngineCapability
import dev.zeroinput.engine.api.EngineDescriptor
import dev.zeroinput.engine.api.EngineSnapshot
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.InputSessionState
import dev.zeroinput.ime.core.privacy.PrivacyReason
import dev.zeroinput.ime.core.privacy.SessionPrivacy
import dev.zeroinput.ime.ui.R as UiR

class KeyboardAppearanceActivity : AppCompatActivity() {
    private val graph by lazy { (application as ZeroInputApplication).graph }
    private val settings get() = graph.settings
    private val binding by lazy { KeyboardAppearanceBinding(graph.keyboardBackgrounds) }
    private lateinit var preview: FrameLayout
    private lateinit var options: ScrollView
    private lateinit var status: TextView
    private var keyboard: ZeroInputView? = null
    private var selected = KeyboardAppearance()
    private var operation: AutoCloseable? = null
    private var dialog: androidx.appcompat.app.AlertDialog? = null
    private var visible = false
    private var previewExpanded = false
    private var selectedSection = AppearanceSection.STYLE
    private var restoredScroll: Int? = null
    private var candidatePreviewSwitch: SwitchMaterial? = null
    private var previewTheme: dev.zeroinput.ime.ui.KeyboardTheme? = null
    private val previewSession by lazy {
        InputSessionState(snapshot = EngineSnapshot("nihao", "nihao",
            resources.getStringArray(UiR.array.expanded_candidates_preview_words).mapIndexed { index, text ->
                Candidate("preview:$index", text)
            }))
    }
    private val toolbarPreview by lazy {
        InputSessionState(
            privacy = SessionPrivacy(false, true, true, PrivacyReason.NONE),
            engineDescriptor = EngineDescriptor(
                id = "preview", displayName = "Preview", version = "1", languages = setOf(InputLanguage.CHINESE),
                capabilities = setOf(EngineCapability.CHINESE_SCRIPT, EngineCapability.NINE_KEY_PINYIN, EngineCapability.FUZZY_PINYIN),
            ),
        )
    }
    private val picker = registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: android.content.Context, input: Array<String>): Intent =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }) { uri ->
        if (uri != null) {
            beginOperation()
            operation = graph.keyboardBackgrounds.import(uri, ::operationReplaced) { success ->
                operation = null
                setBusy(false)
                if (!success) message(UiR.string.appearance_image_failed)
                refreshOptions()
            }
        } else if (operation == null) refreshOptions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        selected = settings.keyboardAppearance
        previewExpanded = savedInstanceState?.getBoolean("candidatePreview", false) ?: false
        selectedSection = AppearanceSection.entries.firstOrNull {
            it.name == savedInstanceState?.getString("appearance.section")
        } ?: AppearanceSection.STYLE
        restoredScroll = savedInstanceState?.getInt("appearance.scroll", 0)
        setContentView(content())
        refreshOptions()
    }

    override fun onPause() { keyboard?.cancelPendingGestures(); super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("candidatePreview", previewExpanded)
        outState.putString("appearance.section", selectedSection.name)
        outState.putInt("appearance.scroll", options.scrollY)
        super.onSaveInstanceState(outState)
    }
    override fun onStart() {
        super.onStart()
        visible = true
        if (operation == null && selected != settings.keyboardAppearance) refreshOptions() else updatePreview()
    }
    override fun onStop() {
        dialog?.dismiss()
        dialog = null
        visible = false
        preview.visibility = View.INVISIBLE
        binding.close()
        super.onStop()
    }
    override fun onDestroy() {
        operation?.close()
        binding.close()
        keyboard?.release()
        super.onDestroy()
    }

    private fun content() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        addView(MaterialToolbar(this@KeyboardAppearanceActivity).apply {
            setTitle(R.string.keyboard_appearance)
            setNavigationIcon(R.drawable.ic_arrow_back)
            navigationContentDescription = getString(R.string.navigate_up)
            setNavigationOnClickListener { finish() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        status = TextView(context).apply { visibility = View.GONE; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        addView(status)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        addView(LinearLayout(context).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            preview = object : FrameLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val limit = if (!landscape && selectedSection == AppearanceSection.WORK_PANELS &&
                        MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST
                    ) MeasureSpec.makeMeasureSpec((MeasureSpec.getSize(heightMeasureSpec) - dp(144)).coerceAtLeast(0),
                        MeasureSpec.AT_MOST) else heightMeasureSpec
                    super.onMeasure(widthMeasureSpec, limit)
                }
            }.apply {
                contentDescription = getString(R.string.keyboard_preview)
                visibility = View.INVISIBLE
            }
            addView(preview, if (landscape) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            options = ScrollView(context).apply { isFillViewport = true }
            addView(options, if (landscape) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun refreshOptions() {
        selected = settings.keyboardAppearance
        val scroll = restoredScroll ?: options.scrollY
        restoredScroll = null
        options.removeAllViews()
        options.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            candidatePreviewSwitch = SwitchMaterial(context).apply {
                setText(UiR.string.expanded_candidates_preview)
                isChecked = previewExpanded
                minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
                setOnCheckedChangeListener { _, enabled ->
                    if (previewExpanded == enabled) return@setOnCheckedChangeListener
                    previewExpanded = enabled
                    keyboard?.setCandidatesExpanded(enabled)
                }
            }.also { addView(it) }
            addView(SwitchMaterial(context).apply {
                setText(UiR.string.glide_enabled); isChecked = settings.glideTypingEnabled
                minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
                setOnCheckedChangeListener { _, enabled -> settings.glideTypingEnabled = enabled }
            })
            addView(AppearanceOptionsView(context, selected, ::select, ::chooseImage,
                { confirmReset(false) }, { confirmReset(true) }, selectedSection, ::showDialog) { section ->
                    if (selectedSection == AppearanceSection.TOOLBAR) keyboard?.returnToKeyboard()
                    selectedSection = section
                    updatePreview()
                    options.post { options.scrollTo(0, 0) }
                })
        })
        options.post { options.scrollTo(0, scroll) }
        updatePreview()
    }

    private fun syncCandidatePreview(expanded: Boolean) {
        previewExpanded = expanded
        candidatePreviewSwitch?.isChecked = expanded
    }

    private fun select(edit: KeyboardAppearance.() -> KeyboardAppearance, commit: Boolean): KeyboardAppearance {
        val appearance = if (commit) settings.editKeyboardAppearance(edit) else selected.edit().sanitized()
        val deferBlur = !commit && selected.backgroundBlur != appearance.backgroundBlur
        if (selected.expandedCandidates != appearance.expandedCandidates) syncCandidatePreview(true)
        selected = appearance
        if (!deferBlur) updatePreview()
        return appearance
    }

    private fun updatePreview() {
        if (!visible || operation != null) return
        val workPanel = selectedSection == AppearanceSection.WORK_PANELS
        val toolbar = selectedSection == AppearanceSection.TOOLBAR
        candidatePreviewSwitch?.visibility = if (workPanel || toolbar) View.GONE else View.VISIBLE
        if (keyboard == null || previewTheme != selected.theme) {
            keyboard?.release()
            preview.removeAllViews()
            keyboard = ZeroInputView(KeyboardThemeContext.create(this, selected.theme)).apply {
                // No editor, engine or personal-data callbacks exist in the preview.
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                onCandidatesExpandedChanged = { expanded ->
                    // A temporary toolbar or work panel preview should not overwrite this choice.
                    if (candidatePreviewSwitch?.visibility == View.VISIBLE) syncCandidatePreview(expanded)
                }
            }.also { preview.addView(it) }
            previewTheme = selected.theme
        }
        keyboard?.let { view ->
            view.renderCopySelectionAvailable(toolbar)
            view.renderAiFeatureEnabled(graph.aiConfigurationSnapshot()?.enabled == true)
            if (toolbar) {
                view.returnToKeyboard()
                view.renderSession(toolbarPreview)
            } else if (workPanel) {
                if (!view.isPrivateDraftOpen) view.openPrivateDraft()
                view.renderPrivateDraft("••••", hasInput = true, previewSession, busy = false, showFull = false)
            } else {
                if (view.isPrivateDraftOpen) view.closeAuxiliaryInput()
                view.renderSession(previewSession)
                view.setCandidatesExpanded(previewExpanded)
            }
            binding.apply(view, selected) { success ->
                if (visible) preview.visibility = View.VISIBLE
                if (!success) message(UiR.string.appearance_image_missing)
            }
        }
        preview.requestLayout()
    }

    private fun chooseImage() {
        launchSystemPage(showError = {
            refreshOptions()
            message(UiR.string.appearance_image_failed)
        }) {
            picker.launch(arrayOf("image/jpeg", "image/png", "image/webp"))
        }
    }

    private fun confirmReset(all: Boolean) {
        showDialog(MaterialAlertDialogBuilder(this)
            .setTitle(if (all) UiR.string.appearance_reset_title else UiR.string.appearance_remove_title)
            .setMessage(if (all) UiR.string.appearance_reset_message else UiR.string.appearance_remove_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (all) settings.keyboardAppearance = KeyboardAppearance()
                beginOperation()
                operation = graph.keyboardBackgrounds.remove(::operationReplaced) { success ->
                    operation = null
                    setBusy(false)
                    if (!success) message(UiR.string.appearance_delete_failed)
                    refreshOptions()
                }
            }.create())
    }

    private fun showDialog(value: androidx.appcompat.app.AlertDialog) {
        dialog?.dismiss()
        dialog = value
        value.show()
    }

    private fun beginOperation() {
        // Withdraw this page's old callbacks before a new request can take over its busy state.
        operation?.close()
        // The store advances its generation on import or deletion. A retired preview is not a load error.
        binding.close()
        setBusy(true)
    }

    private fun operationReplaced() {
        operation = null
        setBusy(false)
        if (visible) refreshOptions()
    }

    private fun setBusy(busy: Boolean) {
        status.visibility = if (busy) View.VISIBLE else View.GONE
        status.setText(UiR.string.appearance_loading)
        fun enable(view: View) {
            view.isEnabled = !busy
            if (view is ViewGroup) for (index in 0 until view.childCount) enable(view.getChildAt(index))
        }
        enable(options)
    }

    private fun message(label: Int) { Toast.makeText(this, label, Toast.LENGTH_LONG).show() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
