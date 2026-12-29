package dev.zeroinput.ime.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import dev.zeroinput.ime.ui.CipherAction.*
import com.google.android.material.R as MaterialR

enum class CipherFormat { ENHANCED, JWE, XIANYU }

enum class CipherAction {
    ENHANCED, JWE, XIANYU, ENCRYPT, DECRYPT, BODY, CREDENTIAL, REVEAL, CLEAR,
    CREDENTIAL_MODE, KEY_FILE, KEY_BITS, GENERATE_KEY, ALGORITHMS, COST, SELECTION, RUN, CLOSE, EDIT, PASTE, SAVE,
}

/** Display values only. The workspace decides which field, if any, may be revealed. */
data class CipherUiState(
    val format: CipherFormat = CipherFormat.ENHANCED,
    val decrypt: Boolean = false,
    val field: StegoField = StegoField.SECRET,
    val body: StegoFieldUi = StegoFieldUi(""),
    val credential: String = "",
    val revealed: Boolean = false,
    val credentialMode: String = "",
    val fileRequired: Boolean = false,
    val fileReady: Boolean = false,
    val randomKey: Boolean = false,
    val credentialRequired: Boolean = true,
    val keyBits: Int = 256,
    val algorithms: String = "",
    val cost: String = "",
    val busy: Boolean = false,
    val result: Boolean = false,
    val status: String = "",
    val startExpanded: Boolean = false,
)

/** Focus-free fields share the IME's local keyboard. Only the host can submit ciphertext. */
class CipherPanelView(context: Context) : LinearLayout(context) {
    var onAction: (CipherAction) -> Unit = {}
    var onCaret: (KeyboardAction.MoveDraftCaret) -> Unit = {}
    private val commands = mutableMapOf<CipherAction, PanelButton>()
    private var format: CipherFormat? = null
    private var activeField: StegoField? = null
    private var decrypt = false
    private var result = false
    private var busy = false
    private var revealed = false
    private var expanded = false
    private var scrollRevision = 0L

    val choices: View = row(
        command(ENHANCED, R.string.cipher_enhanced),
        command(JWE, R.string.cipher_jwe),
        command(XIANYU, R.string.cipher_xianyu),
    ).apply {
        protect()
        // Consume gaps and taps on disabled choices above the normal keyboard toolbar.
        isClickable = true
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val body = field(BODY, R.string.cipher_body, R.string.cipher_body_hint)
    private val credential = field(CREDENTIAL, R.string.cipher_credential, R.string.cipher_credential_hint)
    private val warning = note().apply {
        setText(R.string.cipher_warning)
        setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorError))
    }
    private val status = note().apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val randomHint = note().apply { setText(R.string.cipher_random_hint) }
    private val summary = note()
    private val help = note()
    private val scroll = ScrollView(context).apply {
        isFillViewport = true
        isSaveEnabled = false
        isFocusable = false
    }
    private val settings = column().apply {
        addView(row(command(ALGORITHMS, R.string.cipher_algorithms), command(COST, R.string.cipher_cost)))
        addView(summary)
        addView(help)
    }
    private val options = button(R.string.cipher_options).apply {
        iconGravity = MaterialButton.ICON_GRAVITY_TEXT_END
        iconPadding = 0
        iconSize = dp(16)
        setOnClickListener {
            if (!isEnabled || format == null || decrypt || result || busy) return@setOnClickListener
            cancelPendingGestures()
            expanded = !expanded
            showOptions()
            if (expanded) bringIntoView(settings) else showActiveInput()
        }
    }

    init {
        orientation = VERTICAL
        protect()
        val content = column().apply {
            setPadding(dp(6), 0, dp(6), dp(4))
            addView(row(command(ENCRYPT, R.string.cipher_encrypt), command(DECRYPT, R.string.cipher_decrypt),
                command(CLOSE, R.string.cipher_close)))
            addView(warning)
            addView(LinearLayout(context).apply {
                isBaselineAligned = false
                addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(command(PASTE, R.string.cipher_paste), LayoutParams(dp(56), dp(48)))
            }, fieldParams())
            addView(credential, fieldParams())
            addView(row(command(CREDENTIAL_MODE, R.string.cipher_credential_mode), command(CLEAR, R.string.cipher_clear)))
            addView(command(KEY_FILE, R.string.cipher_key_file), LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
            addView(row(command(KEY_BITS, R.string.cipher_key_bits), command(GENERATE_KEY, R.string.cipher_generate_key)))
            addView(randomHint)
            addView(status)
            addView(settings)
        }
        scroll.addView(content)
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(row(command(REVEAL, R.string.cipher_reveal), options, command(SELECTION, R.string.cipher_selection),
            command(RUN, R.string.cipher_run), command(EDIT, R.string.cipher_edit),
            command(SAVE, R.string.cipher_save)))
        clear()
    }

    fun render(value: CipherUiState) {
        val reset = format != value.format || decrypt != value.decrypt || result != value.result
        val focusChanged = activeField != value.field || revealed != value.revealed
        val firstInput = if (value.field == StegoField.CREDENTIAL) {
            credential.body.text.isEmpty() && value.credential.isNotEmpty()
        } else body.body.text.isEmpty() && value.body.text.isNotEmpty()
        val openSettings = format == null && value.startExpanded
        if (reset || focusChanged || busy != value.busy) cancelPendingGestures()
        if (format == null) expanded = value.startExpanded
        format = value.format
        activeField = value.field
        decrypt = value.decrypt
        result = value.result
        busy = value.busy
        revealed = value.revealed
        renderFields(value)
        renderControls(value)
        renderSettings(value)
        status.isVisible = value.status.isNotEmpty()
        if (status.text != value.status) status.text = value.status
        when {
            openSettings && settings.isVisible && !warning.isVisible -> bringIntoView(settings)
            reset || busy -> {
                // A newly selected compatibility warning starts in view, inside the scroll area.
                scrollRevision++
                scroll.scrollTo(0, 0)
            }
            focusChanged || firstInput -> showActiveInput()
        }
    }

    private fun renderFields(value: CipherUiState) {
        val selectingKey = !result && activeField == StegoField.CREDENTIAL
        val label = when {
            result -> R.string.cipher_result
            decrypt -> R.string.cipher_carrier
            else -> R.string.cipher_body
        }
        if (body.title.text != context.getString(label)) body.title.setText(label)
        val hint = if (decrypt) R.string.cipher_carrier_hint else R.string.cipher_body_hint
        if (body.body.hint != context.getString(hint)) body.body.setHint(hint)
        val enabled = !result && !busy
        body.render(value.body, !result && !selectingKey, enabled, revealed && !selectingKey)
        credential.isVisible = !result && value.credentialRequired
        credential.render(if (credential.isVisible) StegoFieldUi(value.credential) else null,
            selectingKey, enabled, revealed && selectingKey)
    }

    private fun renderControls(value: CipherUiState) {
        val editable = !result && !busy
        commands.forEach { (action, control) ->
            control.isEnabled = when (action) {
                CLOSE -> true
                SAVE -> result && decrypt && !busy
                REVEAL, EDIT -> !busy
                else -> editable
            }
        }
        commands.getValue(ENHANCED).isSelected = format == CipherFormat.ENHANCED
        commands.getValue(JWE).isSelected = format == CipherFormat.JWE
        commands.getValue(XIANYU).isSelected = format == CipherFormat.XIANYU
        commands.getValue(ENCRYPT).isSelected = !decrypt
        commands.getValue(DECRYPT).isSelected = decrypt
        commands.getValue(CLEAR).isVisible = !result
        commands.getValue(PASTE).apply {
            isVisible = !result
            val target = context.getString(if (decrypt) R.string.cipher_paste_ciphertext else R.string.cipher_paste_text)
            if (contentDescription != target) contentDescription = target
        }
        commands.getValue(SAVE).isVisible = result && decrypt
        commands.getValue(SELECTION).isVisible = decrypt && !result
        commands.getValue(EDIT).isVisible = result
        commands.getValue(REVEAL).apply {
            isVisible = result || !decrypt || activeField == StegoField.CREDENTIAL && value.credentialRequired
            label(if (revealed) R.string.cipher_mask else R.string.cipher_reveal)
        }
        commands.getValue(RUN).apply {
            isVisible = !result
            label(when {
                busy -> R.string.stego_working
                decrypt -> R.string.cipher_view
                else -> R.string.cipher_run
            })
        }
        commands.getValue(CREDENTIAL_MODE).apply {
            isVisible = !result
            val name = context.getString(R.string.cipher_credential_mode)
            val mode = value.credentialMode.ifEmpty { name }
            val description = context.getString(R.string.cipher_choice, name, mode)
            if (contentDescription != description) {
                contentDescription = description
                text = context.getString(R.string.stego_current_choice, mode)
            }
        }
        commands.getValue(KEY_FILE).apply {
            isVisible = !result && value.fileRequired
            label(if (value.fileReady) R.string.cipher_key_file_ready else R.string.cipher_key_file)
        }
        val generate = !result && !decrypt && value.randomKey
        commands.getValue(KEY_BITS).apply {
            isVisible = generate && format != CipherFormat.JWE
            if (isVisible) {
                val bits = resources.getQuantityString(R.plurals.stego_bits_value, value.keyBits, value.keyBits)
                text = context.getString(R.string.cipher_choice, context.getString(R.string.cipher_key_bits), bits)
            }
        }
        commands.getValue(GENERATE_KEY).isVisible = generate
        randomHint.isVisible = generate
    }

    private fun renderSettings(value: CipherUiState) {
        val configurable = !decrypt && !result && format != CipherFormat.JWE
        commands.getValue(ALGORITHMS).isVisible = configurable && value.algorithms.isNotEmpty()
        commands.getValue(COST).isVisible = configurable && value.cost.isNotEmpty()
        warning.isVisible = !result && !decrypt && format == CipherFormat.JWE
        val details = listOf(value.algorithms, value.cost).filter(String::isNotEmpty).joinToString("\n")
        if (summary.text != details) summary.text = details
        summary.isVisible = details.isNotEmpty()
        help.label(when (value.format) {
            CipherFormat.ENHANCED -> R.string.cipher_enhanced_help
            CipherFormat.JWE -> R.string.cipher_jwe_help
            CipherFormat.XIANYU -> R.string.cipher_xianyu_help
        })
        options.isEnabled = !busy
        showOptions()
    }

    private fun showOptions() {
        options.isVisible = !decrypt && !result
        settings.isVisible = options.isVisible && expanded
        if (options.isSelected != expanded || options.icon == null) {
            options.isSelected = expanded
            options.setIconResource(if (expanded) R.drawable.stego_expand_less else R.drawable.stego_expand_more)
            options.contentDescription = context.getString(
                if (expanded) R.string.stego_collapse_section else R.string.stego_expand_section, options.text)
        }
    }

    private fun showActiveInput() = bringIntoView(
        if (!result && activeField == StegoField.CREDENTIAL) credential.body else body.body
    )

    private fun bringIntoView(target: View) {
        val expected = ++scrollRevision
        scroll.doOnLayout {
            if (expected == scrollRevision && target.isShown) target.requestRectangleOnScreen(
                Rect(0, 0, target.width, minOf(target.height, scroll.height)), true)
        }
    }

    fun cancelPendingGestures() {
        choices.cancelPendingInputEvents()
        cancelPendingInputEvents()
        body.body.isPressed = false
        credential.body.isPressed = false
    }

    fun clear() {
        cancelPendingGestures()
        scrollRevision++
        format = null
        activeField = null
        result = false
        busy = false
        decrypt = false
        revealed = false
        expanded = false
        commands.values.forEach { it.isSelected = false; it.isEnabled = false }
        options.isEnabled = false
        showOptions()
        warning.isVisible = false
        status.text = ""
        summary.text = ""
        body.clear()
        credential.clear()
        scroll.scrollTo(0, 0)
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    private fun View.protect() {
        isSaveEnabled = false
        isSaveFromParentEnabled = false
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 34) setAccessibilityDataSensitive(ACCESSIBILITY_DATA_SENSITIVE_YES)
    }

    private fun field(action: CipherAction, label: Int, hint: Int) = StegoFieldView(context, label, hint).apply {
        title.setOnClickListener { if (format != null && !result && !busy && isShown) onAction(action) }
        body.setOnClickListener { if (!title.isSelected) title.performClick() }
        body.onCaretRequested = { if (!busy && !result && title.isSelected && isShown) onCaret(it) }
    }

    private fun fieldParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = dp(4)
    }

    private fun row(vararg controls: PanelButton) = LinearLayout(context).apply {
        isBaselineAligned = false
        controls.forEach {
            addView(it, LayoutParams(0, dp(48), if (it === commands[SAVE]) 1.5f else 1f))
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }

    private fun note() = TextView(context).apply {
        isSaveEnabled = false
        textSize = 13f
        setPadding(dp(6), dp(6), dp(6), dp(6))
        setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurface))
    }

    private fun TextView.label(resource: Int) {
        if (text != context.getString(resource)) setText(resource)
    }

    private fun command(action: CipherAction, label: Int) = button(label, action == RUN || action == SAVE).apply {
        if (action in listOf(ENHANCED, JWE, XIANYU, ENCRYPT, DECRYPT)) styleChoice()
        if (action == EDIT || action == KEY_FILE) styleWorkPanelCommand()
        setOnClickListener { if (format != null && isShown && isEnabled) onAction(action) }
        commands[action] = this
    }

    private fun button(label: Int, primary: Boolean = false): PanelButton {
        val style = if (primary) MaterialR.attr.materialButtonStyle else MaterialR.attr.borderlessButtonStyle
        return PanelButton(context, style).apply {
            setText(label)
            isAllCaps = false
            isSaveEnabled = false
            isFocusable = false
            minWidth = 0
            minimumWidth = 0
            maxLines = 2
            letterSpacing = 0f
            cornerRadius = dp(8)
            insetTop = dp(3)
            insetBottom = dp(3)
            setPadding(dp(2), 0, dp(2), 0)
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
            filterTouchesWhenObscured = true
        }
    }

    private fun PanelButton.styleChoice() {
        val states = arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf())
        val onSurface = MaterialColors.getColor(this, MaterialR.attr.colorOnSurface)
        setTextColor(ColorStateList(states, intArrayOf(
            MaterialColors.getColor(this, MaterialR.attr.colorOnSecondaryContainer, onSurface),
            MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant, onSurface),
        )))
        backgroundTintList = ColorStateList(states, intArrayOf(
            MaterialColors.getColor(this, MaterialR.attr.colorSecondaryContainer), Color.TRANSPARENT,
        ))
    }

    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
}
