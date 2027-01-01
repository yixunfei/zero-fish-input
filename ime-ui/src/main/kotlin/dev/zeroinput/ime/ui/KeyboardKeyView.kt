package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.drawable.StateListDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.AppCompatTextView

// A split pointer-up can also reach other keys as MOVE with the same flags.
internal val MotionEvent.isCancelledRelease: Boolean
    get() = actionMasked == MotionEvent.ACTION_UP && android.os.Build.VERSION.SDK_INT >= 33 &&
        flags and MotionEvent.FLAG_CANCELED != 0

// ViewGroup can clear FLAG_CANCELED when it restores ACTION_UP after interception.
// Normalize at the window boundary and again for releases split between children.
internal inline fun MotionEvent.dispatchWithCancellation(dispatch: (MotionEvent) -> Boolean): Boolean =
    if (isCancelledRelease) dispatchAsCancel(dispatch) else dispatch(this)

/** End the native press or scroll without mutating the event shared with other pointers. */
internal inline fun MotionEvent.dispatchAsCancel(dispatch: (MotionEvent) -> Boolean): Boolean {
    if (actionMasked == MotionEvent.ACTION_CANCEL) return dispatch(this)
    val cancel = MotionEvent.obtainNoHistory(this)
    return try {
        cancel.action = MotionEvent.ACTION_CANCEL
        dispatch(cancel)
    } finally { cancel.recycle() }
}

internal fun View.stayedOnKey(event: MotionEvent, slop: Int = 0): Boolean {
    fun inside(x: Float, y: Float) = x >= -slop && y >= -slop && x < width + slop && y < height + slop

    // A batched move can leave and return between frames. Bound work per event.
    if (event.isCancelledRelease || event.historySize > 32 || !inside(event.x, event.y)) return false
    for (i in 0 until event.historySize) {
        if (!inside(event.getHistoricalX(i), event.getHistoricalY(i))) return false
    }
    return true
}

/** Immediate, rectangular touch target; Android splits different pointers between keys. */
internal class KeyboardKeyView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : AppCompatTextView(context, attrs) {
    private var holding = false
    private var revision = 0L
    private var gestureRevision: Long? = null
    private var gestureAction: KeyboardAction? = null
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var action: KeyboardAction? = null
    private var confirmsComposition = false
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

    fun bind(spec: KeySpec, preserveCaseGesture: Boolean = false, confirmPreedit: Boolean = false) {
        val sameLetter = action is KeyboardAction.Text && spec.action is KeyboardAction.Text &&
            (action as KeyboardAction.Text).value.equals(spec.action.value, ignoreCase = true)
        if (confirmsComposition != confirmPreedit || action != spec.action && !(preserveCaseGesture && holding && sameLetter)) {
            revision++
            cancelTouch()
        }
        confirmsComposition = confirmPreedit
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
            MotionEvent.ACTION_MOVE -> if (!stayedOnKey(event, if (dictation != null) 0 else touchSlop)) cancelTouch()
            MotionEvent.ACTION_POINTER_DOWN -> disarmVoice()
            MotionEvent.ACTION_UP -> {
                val click = holding && !longPressed && stayedOnKey(event, touchSlop)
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

    private fun tile(color: Int, line: Int, radius: Float, inset: Int, appearance: KeyboardAppearance, pressed: Boolean) =
        KeyboardKeyDrawable(color, line, radius, inset, appearance.material, appearance.borders, pressed,
            resources.displayMetrics.density, appearance.background != KeyboardBackground.SOLID)

    private data class KeyPalette(val base: Int, val pressed: Int, val outline: Int, val radius: Float, val inset: Int,
                                  val appearance: KeyboardAppearance)
}
