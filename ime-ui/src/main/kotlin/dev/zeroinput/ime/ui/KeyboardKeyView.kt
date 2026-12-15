package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatTextView

/** Immediate, rectangular touch target; Android splits different pointers between keys. */
internal class KeyboardKeyView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {
    private var holding = false
    private var revision = 0L
    private var gestureRevision: Long? = null
    private var gestureAction: KeyboardAction? = null
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var action: KeyboardAction? = null
    internal val boundAction: KeyboardAction? get() = action
    private var longPressed = false
    private var palette: KeyPalette? = null
    private var activeVoice: DictationTouch? = null
    var dictation: DictationTouch? = null
        set(value) {
            if (field === value) return
            cancelTouch()
            field = value
            filterTouchesWhenObscured = value != null
            if (action == KeyboardAction.Space) {
                contentDescription = context.getString(if (value != null) R.string.dictation_hold else R.string.key_space)
            }
            val mic = value?.let {
                AppCompatResources.getDrawable(context, R.drawable.ic_dictation_mic)?.mutate()?.apply {
                    setTint(currentTextColor)
                }
            }
            setCompoundDrawablesWithIntrinsicBounds(null, null, null, mic)
        }
    private val longPress = Runnable {
        if (!holding) return@Runnable
        val voice = dictation
        if (voice != null && gestureAction == KeyboardAction.Space && isEnabled && isShown) {
            longPressed = true
            activeVoice = voice
            parent.requestDisallowInterceptTouchEvent(true)
            voice.begin()
        } else if (isLongClickable) longPressed = performLongClick()
    }
    var onAction: (KeyboardAction) -> Unit = {}

    init {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        isSoundEffectsEnabled = false
        letterSpacing = 0f
        setPadding(0, 0, 0, 0)
        setOnClickListener { (gestureAction ?: action)?.let(onAction) }
    }

    fun bind(spec: KeySpec, preserveCaseGesture: Boolean = false) {
        val sameLetter = action is KeyboardAction.Text && spec.action is KeyboardAction.Text &&
            (action as KeyboardAction.Text).value.equals(spec.action.value, ignoreCase = true)
        if (action != spec.action && !(preserveCaseGesture && holding && sameLetter)) { revision++; cancelTouch() }
        action = spec.action
        if (text != spec.label) text = spec.label
        contentDescription = if (action == KeyboardAction.Space && dictation != null) {
            context.getString(R.string.dictation_hold)
        } else spec.contentDescription
        isEnabled = spec.enabled
    }

    fun setColors(base: Int, pressed: Int, outline: Int, radius: Float, inset: Int,
                  appearance: KeyboardAppearance = KeyboardAppearance()) {
        val updated = KeyPalette(base, pressed, outline, radius, inset, appearance)
        if (palette == updated) return
        palette = updated
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), tile(pressed, outline, radius, inset, appearance, true))
            addState(intArrayOf(), tile(base, outline, radius, inset, appearance, false))
        }
    }

    override fun performClick(): Boolean {
        val current = gestureRevision == null || gestureRevision == revision
        gestureRevision = null
        if (!isEnabled || !current) return false
        return try { super.performClick() } finally { gestureAction = null }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                holding = true
                longPressed = false
                isPressed = true
                gestureRevision = revision
                gestureAction = action
                if (isLongClickable || dictation != null) postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_MOVE -> if (!inside(event) || dictation != null && !stayedOnKey(event)) cancelTouch()
            MotionEvent.ACTION_POINTER_DOWN -> disarmVoice()
            MotionEvent.ACTION_UP -> {
                val click = holding && !longPressed && inside(event)
                holding = false
                isPressed = false
                removeCallbacks(longPress)
                // View's posted PerformClick can sit behind another frame and queued keys.
                if (activeVoice != null) finishVoice(stayedOnKey(event))
                if (click) performClick()
                cancelTouch()
            }
            MotionEvent.ACTION_CANCEL -> cancelTouch()
        }
        return true
    }

    private fun stayedOnKey(event: MotionEvent): Boolean {
        // A batched move can leave the key and return before the next frame.
        // Cancel if the entire path cannot be checked within the input budget.
        if (event.historySize > 32 || !onKey(event.x, event.y)) return false
        for (i in 0 until event.historySize) {
            if (!onKey(event.getHistoricalX(i), event.getHistoricalY(i))) return false
        }
        return true
    }

    private fun onKey(x: Float, y: Float) = x >= 0 && y >= 0 && x < width && y < height

    fun disarmVoice() {
        if (dictation != null) removeCallbacks(longPress)
        if (activeVoice != null) cancelTouch()
    }

    private fun finishVoice(released: Boolean) {
        val voice = activeVoice ?: return
        activeVoice = null
        parent?.requestDisallowInterceptTouchEvent(false)
        voice.end(released)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus && dictation != null) cancelTouch()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onFilterTouchEventForSecurity(event: MotionEvent): Boolean {
        val accepted = super.onFilterTouchEventForSecurity(event)
        if (!accepted) cancelTouch()
        return accepted
    }

    fun cancelTouch() {
        finishVoice(false)
        holding = false
        isPressed = false
        gestureRevision = null
        gestureAction = null
        removeCallbacks(longPress)
    }

    override fun onDetachedFromWindow() { cancelTouch(); super.onDetachedFromWindow() }

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    private fun inside(event: MotionEvent): Boolean = event.x >= -touchSlop && event.y >= -touchSlop &&
        event.x < width + touchSlop && event.y < height + touchSlop

    private fun tile(color: Int, line: Int, radius: Float, inset: Int, appearance: KeyboardAppearance, pressed: Boolean) =
        KeyboardKeyDrawable(color, line, radius, inset, appearance.material, appearance.borders, pressed,
            resources.displayMetrics.density, appearance.background != KeyboardBackground.SOLID)

    private data class KeyPalette(val base: Int, val pressed: Int, val outline: Int, val radius: Float, val inset: Int,
                                  val appearance: KeyboardAppearance)
}
