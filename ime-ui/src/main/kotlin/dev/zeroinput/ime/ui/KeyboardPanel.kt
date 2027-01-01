package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.graphics.Canvas
import android.graphics.Rect
import dev.zeroinput.engine.api.GlideLayout
import dev.zeroinput.engine.api.GlideKey
import dev.zeroinput.engine.api.GlideRequest
import android.widget.LinearLayout
import android.widget.PopupWindow
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.ViewCompat
import androidx.core.view.isEmpty
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import dev.zeroinput.engine.api.ChineseKeyboardLayout
import dev.zeroinput.engine.api.DoublePinyinScheme
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.ime.core.EditorInputOptions
import dev.zeroinput.ime.core.EditorLayout
import dev.zeroinput.ime.core.EnterAction
import java.util.Locale

class KeyboardPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    private data class KeyLayoutIdentity(val widthWeight: Float, val action: KeyboardAction)

    var onAction: (KeyboardAction) -> Unit = {}
    var onUserInteraction: () -> Unit = {}
    var onPageChanged: () -> Unit = {}
    var onClearComposition: () -> Boolean = { false }
    private var backspaceRepeater: BackspaceRepeater? = null
    private var page = KeyboardPage.LETTERS
    private var symbolPage = 0
    private var shift = Shift.OFF
    private var automaticShift = false
    private var manualCase = false

    fun applySentenceCase(uppercase: Boolean) {
        if (manualCase || shift == Shift.LOCKED) return
        val requested = uppercase && !composing && page == KeyboardPage.LETTERS &&
            language.language == InputLanguage.ENGLISH && !language.languagePack
        if (automaticShift == requested) return
        automaticShift = requested
        shift = if (requested) Shift.ON else Shift.OFF
        render(preserveCaseGestures = true)
    }

    private fun resetCase() {
        automaticShift = false
        manualCase = false
        shift = Shift.OFF
    }
    private var language = KeyboardLanguage(InputLanguage.CHINESE)
    private val languageLabel: String get() = context.getString(language.labelResource)
    private var symbolGroupsPopup: android.widget.PopupMenu? = null
    private var alternativesPopup: PopupWindow? = null
    private var keyboardLayout = ChineseKeyboardLayout.FULL
    private var chinesePunctuation = true
    private var doublePinyinScheme = DoublePinyinScheme.OFF
    private var editor = EditorInputOptions()
    private var composing = false
    private var shapeQuery = false
    private var syllableSelection = false
    private var shiftSpec: KeySpec? = null
    private var heightPreset = KeyboardHeight.STANDARD
    private var heightScale = 1f
    private var compact = false
    private var landscape = false
    private var pairedSymbolsEnabled = true
    private var symbolSwipeStartX = 0f
    private var symbolSwipeStartY = 0f
    private var symbolSwipeActive = false
    private var gestureRevision = 0L
    private var touchRevision = -1L
    private var layoutIdentity = emptyList<List<KeyLayoutIdentity>>()
    private val keys = mutableListOf<KeyboardKeyView>()
    internal var spaceDictation: DictationTouch? = null
        set(value) {
            if (field === value) return
            field = value
            keys.filter { it.boundAction == KeyboardAction.Space }.forEach { it.dictation = value }
        }
    private val glide = GlideTouchTracker(this, ::glideKeys)
    private var glideLayout: GlideLayout? = null
    var onGlideStarted: () -> Unit = {}
    var onGlideRequest: (GlideRequest, GlideLetterCase) -> Unit = { _, _ -> }
    private var radius = 0f
    private var inset = 0
    private var appearance = KeyboardAppearance()
    private var colorsResolved = false
    private var surfaceColor = 0
    private var surfaceVariantColor = 0
    private var primaryContainerColor = 0
    private var onSurfaceColor = 0
    private var outlineColor = 0
    private var enterSpec: KeySpec? = null
    var keySoundEffectsEnabled: Boolean = false
        set(value) {
            field = value
            keys.forEach { it.isSoundEffectsEnabled = value }
        }

    init {
        orientation = VERTICAL
        isMotionEventSplittingEnabled = true
        context.withStyledAttributes(attrs = R.styleable.KeyboardKeyAppearance) {
            radius = getDimension(R.styleable.KeyboardKeyAppearance_keyboardKeyRadius, 0f)
            inset = getDimensionPixelSize(R.styleable.KeyboardKeyAppearance_keyboardKeyInset, 0)
        }
        render()
        glide.onStarted = { onGlideStarted() }
        glide.onRecognize = { request ->
            val letterCase = when (shift) { Shift.OFF -> GlideLetterCase.LOWER; Shift.ON -> GlideLetterCase.INITIAL_CAPITAL; Shift.LOCKED -> GlideLetterCase.UPPER }
            dispatchWithCase { onGlideRequest(request, letterCase) }
        }
    }

    fun configureGlide(layout: GlideLayout?) { glideLayout = layout; updateGlideLayout() }

    fun applyAppearance(value: KeyboardAppearance) {
        appearance = value.sanitized()
        colorsResolved = false
        radius = if (appearance.material == KeyboardMaterial.CLASSIC) 0f else dp(appearance.cornerRadius).toFloat()
        inset = if (appearance.material == KeyboardMaterial.CLASSIC) 0 else dp(appearance.keySpacing)
        render()
    }

    private fun updateGlideLayout() {
        glide.layout = if (!shapeQuery && page == KeyboardPage.LETTERS && editor.layout == EditorLayout.TEXT) glideLayout else null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // A replacement editor may reuse all the same child views, even during DOWN.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) touchRevision = gestureRevision
        val revision = touchRevision
        if (revision != gestureRevision) return true
        if (event.actionMasked == MotionEvent.ACTION_CANCEL || event.actionMasked == MotionEvent.ACTION_UP) {
            touchRevision = -1L
        }
        if (event.isCancelledRelease) {
            symbolSwipeActive = false
            glide.cancel()
            cancelChildTouches(event)
            return true
        }
        if (page == KeyboardPage.SYMBOLS || page == KeyboardPage.MORE_SYMBOLS) {
            if (event.pointerCount > 1) {
                cancelPendingGestures()
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    symbolSwipeStartX = event.x
                    symbolSwipeStartY = event.y
                    symbolSwipeActive = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - symbolSwipeStartX
                    val dy = event.y - symbolSwipeStartY
                    if (!symbolSwipeActive && kotlin.math.abs(dx) > dp(24) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f) {
                        symbolSwipeActive = true
                        cancelKeyGestures()
                        cancelChildTouches(event)
                    }
                    if (symbolSwipeActive) return true
                }
                MotionEvent.ACTION_UP -> {
                    if (symbolSwipeActive) {
                        val direction = event.x - symbolSwipeStartX
                        if (kotlin.math.abs(direction) > dp(48)) showSymbolPage(symbolPage + if (direction < 0) 1 else -1)
                        symbolSwipeActive = false
                        return true
                    }
                    symbolSwipeActive = false
                }
                MotionEvent.ACTION_CANCEL -> symbolSwipeActive = false
            }
        }
        if (glide.touch(event)) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE) cancelChildTouches(event)
            return true
        }
        if (revision != gestureRevision) return true
        return super.dispatchTouchEvent(event)
    }

    private fun cancelChildTouches(event: MotionEvent) {
        val cancel = MotionEvent.obtainNoHistory(event)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
        } finally { cancel.recycle() }
    }

    internal fun disarmSpaceDictation() {
        if (spaceDictation != null) keys.forEach { it.disarmVoice() }
    }

    override fun dispatchDraw(canvas: Canvas) { super.dispatchDraw(canvas); glide.draw(canvas) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val available = (measuredHeight - paddingTop - paddingBottom).coerceAtLeast(0)
        if (isEmpty() || available >= preferredHeight) return
        // Very short windows cannot fit the preferred rows. Keep every row
        // reachable rather than clipping the bottom keys outside the IME.
        val rowWidth = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
        for (index in 0 until childCount) {
            val top = available * index / childCount
            val bottom = available * (index + 1) / childCount
            getChildAt(index).measure(MeasureSpec.makeMeasureSpec(rowWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(bottom - top, MeasureSpec.EXACTLY))
        }
    }

    private fun glideKeys(): List<GlideKey> {
        if (width <= 0 || height <= 0) return emptyList()
        return keys.mapNotNull { key ->
            val text = when (val action = key.boundAction) {
                is KeyboardAction.Text -> action.value
                is KeyboardAction.LiteralText -> action.value.takeIf { action.mayExtendPinyin } ?: return@mapNotNull null
                else -> return@mapNotNull null
            }
            val code = text.singleOrNull()?.lowercaseChar() ?: return@mapNotNull null
            if (code !in 'a'..'z' && code !in '2'..'9' && code != ';') return@mapNotNull null
            // TextView can scroll its text internally; map its viewport, not its content origin.
            val rect = Rect()
            key.getDrawingRect(rect)
            offsetDescendantRectToMyCoords(key, rect)
            if (!rect.intersect(0, 0, width, height) || rect.isEmpty) return@mapNotNull null
            GlideKey(code, rect.left.toFloat() / width, rect.top.toFloat() / height,
                rect.right.toFloat() / width, rect.bottom.toFloat() / height)
        }
    }

    fun setLanguage(value: InputLanguage, languagePack: Boolean = false) {
        val updated = KeyboardLanguage(value, languagePack)
        if (language == updated) return
        language = updated
        resetCase()
        render()
    }

    fun setHeight(value: KeyboardHeight) {
        if (heightPreset == value) return
        cancelPendingGestures()
        heightPreset = value
        for (index in 0 until childCount) getChildAt(index).layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, rowHeight())
    }

    fun setHeightScale(value: Float) {
        val normalized = value.takeIf { it.isFinite() }?.coerceIn(0.8f, 1.4f) ?: 1f
        if (heightScale == normalized) return
        cancelPendingGestures()
        heightScale = normalized
        for (index in 0 until childCount) getChildAt(index).layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, rowHeight())
    }

    /** Applies the compact key geometry chosen from the current IME viewport. */
    fun setViewportLayout(value: Boolean, landscape: Boolean) {
        if (compact == value && this.landscape == landscape) return
        compact = value
        this.landscape = landscape
        render()
        for (index in 0 until childCount) getChildAt(index).layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, rowHeight())
    }

    fun setPairedSymbolsEnabled(value: Boolean) {
        if (pairedSymbolsEnabled == value) return
        pairedSymbolsEnabled = value
    }

    fun startEditor(value: EditorInputOptions, restarting: Boolean = false, shapeQuery: Boolean = false) {
        val preservePage = restarting && editor == value && this.shapeQuery == shapeQuery
        this.shapeQuery = shapeQuery
        editor = value
        composing = false
        resetCase()
        if (!preservePage) {
            page = if (value.layout == EditorLayout.TEXT) KeyboardPage.LETTERS else KeyboardPage.NUMERIC
            symbolPage = 0
        }
        render()
    }

    fun setComposing(value: Boolean) {
        if (composing == value) return
        composing = value
        // A physical key can start a word before the platform acknowledges its preedit.
        // Reset the automatic hint immediately, keeping manual Shift and held letters intact.
        if (value && automaticShift) {
            applySentenceCase(false)
            return
        }
        // Rebind the intent even when a newline and a confirmation have the same label.
        // Every layout exposes at most one Enter key, so the spec captured
        // during the last render is reused instead of rebuilding the layout.
        val spec = enterSpec ?: return
        keys.forEach { key -> if (key.boundAction == KeyboardAction.Enter) bind(key, spec) }
    }

    fun setSyllableSelection(value: Boolean) {
        if (syllableSelection == value) return
        syllableSelection = value
        val spec = shiftSpec ?: return
        keys.filter { it.boundAction == KeyboardAction.Shift || it.boundAction == KeyboardAction.InsertPinyinSeparator }
            .forEach { bind(it, spec) }
    }

    fun showLetters() {
        changePage(if (editor.layout == EditorLayout.TEXT) KeyboardPage.LETTERS else KeyboardPage.NUMERIC)
    }

    fun showNumbers() = changePage(KeyboardPage.NUMERIC)

    private fun beginInteraction(): Boolean {
        val revision = gestureRevision
        onUserInteraction()
        return revision == gestureRevision
    }

    private fun showSymbolGroups() {
        val anchor = keys.firstOrNull { it.boundAction == KeyboardAction.ShowSymbolGroups } ?: return
        if (!beginInteraction()) return
        symbolGroupsPopup?.dismiss()
        val popup = android.widget.PopupMenu(context, anchor).apply {
            SymbolPages.groups.forEachIndexed { index, group -> menu.add(0, index, index, group.label) }
            setOnMenuItemClickListener { item ->
                if (symbolGroupsPopup === this) showSymbolPage(SymbolPages.firstPage(item.itemId))
                true
            }
            setOnDismissListener { if (symbolGroupsPopup === it) symbolGroupsPopup = null }
        }
        symbolGroupsPopup = popup
        popup.show()
    }

    private fun showSymbolPage(index: Int) {
        if (!beginInteraction()) return
        symbolPage = Math.floorMod(index, SymbolPages.entries.size)
        page = if (symbolPage == 0) KeyboardPage.SYMBOLS else KeyboardPage.MORE_SYMBOLS
        render()
        onPageChanged()
    }

    private fun changePage(target: KeyboardPage) {
        if (page == target || !beginInteraction()) return
        if (target == KeyboardPage.SYMBOLS) symbolPage = 0
        page = target
        render()
        onPageChanged()
    }

    fun setKeyboardLayout(value: ChineseKeyboardLayout) {
        if (keyboardLayout == value) return
        keyboardLayout = value
        resetCase()
        // Rebinding an unchanged page would cancel held keys and symbol swipes.
        if (page == KeyboardPage.LETTERS) render()
    }

    internal fun setChinesePunctuation(enabled: Boolean) {
        if (chinesePunctuation == enabled) return
        chinesePunctuation = enabled
        if (page == KeyboardPage.LETTERS) render()
    }

    fun setDoublePinyinScheme(value: DoublePinyinScheme) {
        if (doublePinyinScheme == value) return
        doublePinyinScheme = value
        if (page == KeyboardPage.LETTERS) render()
    }

    val canNavigateBack: Boolean get() = page == KeyboardPage.SYMBOLS || page == KeyboardPage.MORE_SYMBOLS ||
        (page == KeyboardPage.NUMERIC && editor.layout == EditorLayout.TEXT)

    fun navigateBack(): Boolean {
        if (!canNavigateBack) return false
        changePage(if (page == KeyboardPage.MORE_SYMBOLS) KeyboardPage.SYMBOLS
            else if (editor.layout == EditorLayout.TEXT) KeyboardPage.LETTERS else KeyboardPage.NUMERIC)
        return true
    }

    private fun specs(): List<List<KeySpec>> = if (shapeQuery) KeyboardLayouts.shapeQuery(context) else (when (page) {
        KeyboardPage.LETTERS -> if (keyboardLayout == ChineseKeyboardLayout.NINE_KEY) {
            KeyboardLayouts.nineKey(context, languageLabel, chinesePunctuation && language.usesChinesePunctuation)
        } else {
            KeyboardLayouts.letters(context, shift != Shift.OFF,
                languageLabel, chinesePunctuation && language.usesChinesePunctuation && shift == Shift.OFF,
                doublePinyinScheme == DoublePinyinScheme.MICROSOFT,
                literalPunctuation = language.usesChinesePunctuation && shift != Shift.OFF)
        }
        KeyboardPage.SYMBOLS, KeyboardPage.MORE_SYMBOLS -> KeyboardLayouts.symbols(context, symbolPage)
        KeyboardPage.NUMERIC -> NumericKeyboardLayout.rows(context, editor)
    }).let { if (compact) CompactKeyboardLayout.rows(it) else it }

    private fun render(preserveCaseGestures: Boolean = false) {
        if (!preserveCaseGestures) cancelPendingGestures()
        updateGlideLayout()
        val rows = specs()
        val updated = rows.map { row -> row.map { it.layoutIdentity() } }
        if (layoutIdentity != updated) rebuild(rows, updated)
        var enter: KeySpec? = null
        var index = 0
        for (row in rows) {
            for (spec in row) {
                if (spec.action == KeyboardAction.Enter) enter = spec
                bind(keys[index++], spec, preserveCaseGestures)
            }
        }
        enterSpec = enter
        shiftSpec = rows.flatten().firstOrNull { it.action == KeyboardAction.Shift }
    }

    private fun rebuild(rows: List<List<KeySpec>>, updated: List<List<KeyLayoutIdentity>>) {
        keys.forEach { it.isEnabled = false; it.onAction = {}; it.setOnLongClickListener(null) }
        removeAllViews()
        keys.clear()
        backspaceRepeater?.cancel()
        backspaceRepeater = null
        layoutIdentity = updated
        rows.forEach { specs ->
            val row = KeyboardRow(context).apply {
                weights = specs.map(KeySpec::widthWeight)
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight())
            }
            specs.forEach { spec -> row.addView(createKey(spec)) }
            addView(row)
        }
    }

    private fun createKey(spec: KeySpec) = KeyboardKeyView(context).apply {
        gravity = Gravity.CENTER
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        isAllCaps = false
        isSoundEffectsEnabled = keySoundEffectsEnabled
        letterSpacing = 0f
        setSingleLine()
        ensureKeyColors()
        setTextColor(onSurfaceColor)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        onAction = ::handleAction
        if (spec.action == KeyboardAction.Backspace) {
            backspaceRepeater = BackspaceRepeater(this, { onClearComposition() }) { onAction(KeyboardAction.Backspace) }
        }
        if (spec.action == KeyboardAction.Shift) {
            setOnLongClickListener {
                if (boundAction == KeyboardAction.InsertPinyinSeparator) {
                    handleAction(KeyboardAction.SelectSyllable)
                    return@setOnLongClickListener true
                }
                if (boundAction != KeyboardAction.Shift) return@setOnLongClickListener false
                if (!beginInteraction()) return@setOnLongClickListener true
                manualCase = true
                automaticShift = false
                shift = if (shift == Shift.LOCKED) Shift.OFF else Shift.LOCKED
                render()
                true
            }
        }
        alternativesFor(spec)?.let { alternatives ->
            setOnLongClickListener { showAlternatives(this, alternatives); true }
        }
        keys += this
    }

    private fun alternativesFor(spec: KeySpec): List<String>? {
        if (shapeQuery) return null
        val value = (spec.action as? KeyboardAction.Text)?.value ?: return null
        if (value.length != 1 || !value[0].isLetterOrDigit()) return null
        return letterAlternatives(value)
    }

    private fun showAlternatives(anchor: View, values: List<String>) {
        if (!beginInteraction()) return
        symbolGroupsPopup?.dismiss()
        symbolGroupsPopup = null
        alternativesPopup?.dismiss()
        val height = dp(56)
        val popup = PopupWindow(ViewGroup.LayoutParams.WRAP_CONTENT, height).apply {
            elevation = dp(8).toFloat()
            setBackgroundDrawable(surfaceColor.toDrawable())
            isOutsideTouchable = true
        }
        val row = object : LinearLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean =
                event.dispatchWithCancellation { super.dispatchTouchEvent(it) }
        }.apply {
            orientation = HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            setBackgroundColor(surfaceColor)
            values.forEach { value ->
                addView(PanelTextButton(context).apply {
                    text = value
                    contentDescription = value
                    gravity = Gravity.CENTER
                    textSize = 20f
                    setTextColor(onSurfaceColor)
                    minWidth = dp(48)
                    minHeight = dp(48)
                    isClickable = true
                    setOnClickListener {
                        if (alternativesPopup !== popup || !beginInteraction() || alternativesPopup !== popup) {
                            return@setOnClickListener
                        }
                        alternativesPopup = null
                        popup.dismiss()
                        handleAction(KeyboardLayouts.symbolAction(value))
                    }
                })
            }
        }
        popup.contentView = row
        alternativesPopup = popup
        popup.setOnDismissListener { if (alternativesPopup === popup) alternativesPopup = null }
        val available = Rect().also(anchor::getWindowVisibleDisplayFrame)
        val location = IntArray(2).also(anchor::getLocationOnScreen)
        val spaceAbove = location[1] - available.top
        popup.showAsDropDown(anchor, 0, if (spaceAbove >= height + dp(8)) -anchor.height - height - dp(8) else 0)
    }

    private fun bind(view: KeyboardKeyView, original: KeySpec, preserveCaseGesture: Boolean = false) {
        ensureKeyColors()
        val spec = if (original.action == KeyboardAction.Enter) {
            val label = context.getString(if (composing) R.string.key_enter else enterLabel())
            original.copy(label = if (composing || editor.enterAction == EnterAction.NEW_LINE) "↵" else label, contentDescription = label)
        } else if (original.action == KeyboardAction.Shift) {
            if (syllableSelection) original.copy(label = context.getString(R.string.key_segment),
                contentDescription = context.getString(R.string.pinyin_separator), action = KeyboardAction.InsertPinyinSeparator)
            else original.copy(label = if (shift == Shift.LOCKED) "⇪" else "⇧")
        } else if (shift == Shift.LOCKED && language.language == InputLanguage.ENGLISH &&
            original.action is KeyboardAction.Text && original.action.value.singleOrNull()?.isUpperCase() == true) {
            // Capture the intent with the pressed letter, before a redraw can change Shift.
            original.copy(action = original.action.copy(capsLock = true))
        } else original
        view.bind(spec, preserveCaseGesture, confirmPreedit = original.action == KeyboardAction.Enter && composing)
        view.dictation = spaceDictation.takeIf { spec.action == KeyboardAction.Space }
        if (original.action == KeyboardAction.Shift) {
            val longPressLabel = if (syllableSelection) R.string.select_single_syllable else R.string.key_caps_lock
            ViewCompat.replaceAccessibilityAction(view, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                context.getString(longPressLabel)) { _, _ -> view.performLongClick() }
        }
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(view, 10,
            if (spec.label.length > 2) 13 else 19, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        val selected = spec.action == KeyboardAction.Shift && shift != Shift.OFF
        view.isSelected = selected
        ViewCompat.setStateDescription(view, when (spec.action) {
            KeyboardAction.Shift -> context.getString(when (shift) {
                Shift.OFF -> R.string.key_lowercase
                Shift.ON -> R.string.key_uppercase
                Shift.LOCKED -> R.string.key_caps_lock
            })
            KeyboardAction.ShowSymbolGroups -> spec.label
            else -> null
        })
        view.setColors(
            if (selected) primaryContainerColor else when (spec.style) {
                KeyStyle.NORMAL -> if (appearance.material == KeyboardMaterial.CLASSIC) surfaceColor else
                    androidx.core.graphics.ColorUtils.blendARGB(surfaceColor, Color.WHITE,
                        if (androidx.core.graphics.ColorUtils.calculateLuminance(surfaceColor) > 0.5) 0.9f else 0.06f)
                KeyStyle.MODIFIER -> surfaceVariantColor
                KeyStyle.PRIMARY -> primaryContainerColor
            },
            primaryContainerColor,
            outlineColor,
            radius, inset, appearance,
        )
    }

    private fun enterLabel(): Int = when (editor.enterAction) {
        EnterAction.NEW_LINE -> R.string.key_enter
        EnterAction.GO -> R.string.key_go
        EnterAction.SEARCH -> R.string.key_search
        EnterAction.SEND -> R.string.key_send
        EnterAction.NEXT -> R.string.key_next
        EnterAction.DONE -> R.string.key_done
        EnterAction.PREVIOUS -> R.string.key_previous
    }

    private inline fun dispatchWithCase(preserveCaseGestures: Boolean = false, dispatch: () -> Unit) {
        val revision = gestureRevision
        dispatch()
        if (gestureRevision == revision && page == KeyboardPage.LETTERS &&
            (shift == Shift.ON || manualCase && shift == Shift.OFF)) {
            resetCase()
            render(preserveCaseGestures)
        }
    }

    private fun handleAction(action: KeyboardAction) {
        when (action) {
            KeyboardAction.Shift -> {
                if (!beginInteraction()) return
                manualCase = true
                automaticShift = false
                shift = if (shift == Shift.OFF) Shift.ON else Shift.OFF
                render()
            }
            KeyboardAction.ShowLetters -> showLetters()
            KeyboardAction.ShowNumbers -> showNumbers()
            KeyboardAction.ShowSymbols -> showSymbolPage(0)
            KeyboardAction.ShowSymbolGroups -> showSymbolGroups()
            KeyboardAction.ShowMoreSymbols -> showSymbolPage(symbolPage + 1)
            KeyboardAction.ShowPreviousSymbols -> showSymbolPage(symbolPage - 1)
            is KeyboardAction.Text -> dispatchWithCase(preserveCaseGestures = true) { onAction(action) }
            is KeyboardAction.LiteralText -> dispatchWithCase(preserveCaseGestures = true) { onAction(action) }
            is KeyboardAction.PairedText -> dispatchWithCase {
                // Keep pinyin and pack delimiters. For contractions, use the same
                // engine-checked apostrophe as the physical keyboard.
                val apostrophe = action.opening == "'" && composing
                onAction(when {
                    apostrophe && language.supportsCompositionDelimiter -> KeyboardAction.Text("'")
                    apostrophe -> KeyboardAction.LiteralText("'", mayExtendPinyin = true)
                    pairedSymbolsEnabled -> action
                    else -> KeyboardAction.LiteralText(action.opening)
                })
            }
            else -> onAction(action)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelTouchStream()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onCancelPendingInputEvents() {
        super.onCancelPendingInputEvents()
        cancelTouchStream()
    }

    fun cancelPendingGestures() = cancelTouchStream(dismissPopups = true)

    // A long-press popup can take window focus while its choices are still valid.
    private fun cancelTouchStream(dismissPopups: Boolean = false) {
        gestureRevision++
        symbolSwipeActive = false
        cancelKeyGestures(dismissPopups)
    }

    private fun cancelKeyGestures(dismissPopups: Boolean = true) {
        if (dismissPopups) {
            symbolGroupsPopup?.dismiss()
            symbolGroupsPopup = null
            alternativesPopup?.dismiss()
            alternativesPopup = null
        }
        glide.cancel()
        backspaceRepeater?.cancel()
        keys.forEach { it.cancelTouch() }
    }
    internal val preferredHeight: Int get() = (0 until childCount).sumOf { getChildAt(it).layoutParams.height }
    override fun onDetachedFromWindow() { cancelPendingGestures(); super.onDetachedFromWindow() }
    private fun rowHeight() = (dp(if (compact) 48 else heightPreset.rowHeight(landscape)) * heightScale).toInt()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun KeySpec.layoutIdentity(): KeyLayoutIdentity {
        val stableAction = when (val value = action) {
            is KeyboardAction.Text -> value.copy(value = value.value.lowercase(Locale.ROOT))
            // Shift changes punctuation routing in place. bind() cancels that key's old press.
            is KeyboardAction.LiteralText -> if (page == KeyboardPage.LETTERS) KeyboardAction.Text(value.value) else value
            else -> value
        }
        return KeyLayoutIdentity(widthWeight, stableAction)
    }
    private fun ensureKeyColors() {
        if (colorsResolved) return
        surfaceColor = color(com.google.android.material.R.attr.colorSurface)
        surfaceVariantColor = color(com.google.android.material.R.attr.colorSurfaceVariant)
        primaryContainerColor = color(com.google.android.material.R.attr.colorPrimaryContainer)
        onSurfaceColor = color(com.google.android.material.R.attr.colorOnSurface)
        outlineColor = androidx.core.graphics.ColorUtils.setAlphaComponent(color(com.google.android.material.R.attr.colorOutline), 80)
        colorsResolved = true
    }

    override fun onAttachedToWindow() {
        // A re-attach can carry a new theme; resolve the key palette again.
        colorsResolved = false
        super.onAttachedToWindow()
    }

    private fun color(attribute: Int): Int = com.google.android.material.color.MaterialColors.getColor(context, attribute, Color.GRAY)
    private enum class Shift { OFF, ON, LOCKED }
}
