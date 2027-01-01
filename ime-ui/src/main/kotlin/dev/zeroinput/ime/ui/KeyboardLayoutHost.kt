package dev.zeroinput.ime.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Hosts every input panel inside one movable, bounded IME surface. */
class KeyboardLayoutHost(context: Context, val keyboard: ZeroInputView) : ViewGroup(context) {
    constructor(context: Context) : this(context, ZeroInputView(context))

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        event.dispatchWithCancellation { super.dispatchTouchEvent(it) }

    var onPlacementChanged: (KeyboardPlacement) -> Unit = {}
    var onInteraction: () -> Unit = {}
    var onBoundsChanged: () -> Unit = {}
    var placement: KeyboardPlacement = KeyboardPlacement()
        private set
    var minimized: Boolean = false
        private set
    private var gesturePlacement = placement
    private var gestureBounds = Rect()
    private val safeInsets = Rect()
    private val windowHeightCache = KeyboardWindowHeightCache()
    private val controls = KeyboardPlacementControls(context)
    private var menu: PopupMenu? = null
    private val restore = TextView(context).apply {
        text = "⌨"
        contentDescription = context.getString(R.string.keyboard_restore)
        gravity = Gravity.CENTER
        textSize = 26f
        isClickable = true
        isFocusable = true
        setOnClickListener { setMinimized(false) }
    }
    private val surface = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(com.google.android.material.color.MaterialColors.getColor(context,
            com.google.android.material.R.attr.colorSurface, Color.WHITE))
        addView(controls, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        addView(keyboard, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(restore, LinearLayout.LayoutParams(dp(56), dp(56)))
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        addView(surface)
        keyboard.setExternalInsets(true)
        keyboard.onPlacementRequested = ::showPlacementMenu
        keyboard.onPanelExpansionChanged = {
            cancelPlacementGestures()
            controls.render(placement.mode, keyboard.isPanelExpanded)
            requestLayout()
            onBoundsChanged()
        }
        controls.onDock = { selectMode(KeyboardPlacementMode.DOCKED) }
        controls.onFlip = { selectMode(if (placement.mode == KeyboardPlacementMode.LEFT_HAND)
            KeyboardPlacementMode.RIGHT_HAND else KeyboardPlacementMode.LEFT_HAND) }
        controls.onMinimize = { setMinimized(true) }
        controls.onGestureStart = {
            gesturePlacement = placement
            gestureBounds = inputBounds()
            onInteraction()
            keyboard.cancelPendingGestures()
        }
        controls.onGestureCancelled = {
            if (placement != gesturePlacement) update(gesturePlacement, false)
        }
        controls.onMove = ::move
        controls.onResize = ::resize
        controls.onAccessibleAdjust = adjust@{ moving, direction ->
            cancelPlacementGestures()
            onInteraction()
            keyboard.cancelPendingGestures()
            if (!moving && keyboard.isPanelExpanded) return@adjust
            update(if (moving) placement.copy(verticalPosition = placement.verticalPosition + direction * 0.1f)
                else placement.resized(direction * 0.05f, direction * 0.05f), true)
        }
        controls.onAccessibleMoveHorizontal = { direction ->
            if (placement.mode == KeyboardPlacementMode.FLOATING) {
                cancelPlacementGestures()
                onInteraction()
                keyboard.cancelPendingGestures()
                update(placement.copy(horizontalPosition = placement.horizontalPosition + direction * 0.1f), true)
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            if (safeInsets != Rect(bars.left, bars.top, bars.right, bars.bottom)) {
                safeInsets.set(bars.left, bars.top, bars.right, bars.bottom)
                windowHeightCache.invalidate()
                requestLayout()
            }
            insets
        }
        render()
    }

    private fun cancelPlacementGestures() {
        controls.cancelPendingInputEvents()
        restore.cancelPendingInputEvents()
        restore.isPressed = false
    }

    fun applyPlacement(value: KeyboardPlacement) {
        cancelPlacementGestures()
        if (value.mode != KeyboardPlacementMode.FLOATING) minimized = false
        update(value, false)
    }

    fun selectMode(mode: KeyboardPlacementMode) {
        cancelPlacementGestures()
        onInteraction()
        minimized = false
        keyboard.cancelPendingGestures()
        update(placement.copy(mode = mode), true)
    }

    fun setMinimized(value: Boolean) {
        if (value && placement.mode != KeyboardPlacementMode.FLOATING) return
        cancelPlacementGestures()
        onInteraction()
        keyboard.cancelPendingGestures()
        minimized = value
        render()
    }

    /** Coordinates relative to this host; only this rectangle accepts IME touches. */
    fun inputBounds(): Rect = Rect(surface.left, surface.top, surface.right, surface.bottom)

    private fun update(value: KeyboardPlacement, persist: Boolean) {
        placement = value.sanitized()
        render()
        if (persist) onPlacementChanged(placement)
    }

    private fun render() {
        controls.visibility = if (!minimized && placement.mode != KeyboardPlacementMode.DOCKED) VISIBLE else GONE
        controls.render(placement.mode, keyboard.isPanelExpanded)
        keyboard.visibility = if (minimized) GONE else VISIBLE
        restore.visibility = if (minimized) VISIBLE else GONE
        keyboard.setLayoutHeightScale(if (placement.mode == KeyboardPlacementMode.FLOATING) placement.heightScale else 1f)
        requestLayout()
        onBoundsChanged()
    }

    private fun showPlacementMenu(anchor: View) {
        onInteraction()
        menu?.dismiss()
        menu = PopupMenu(context, anchor).apply {
            val labels = listOf(R.string.keyboard_docked, R.string.keyboard_left_hand,
                R.string.keyboard_right_hand, R.string.keyboard_floating)
            KeyboardPlacementMode.entries.forEachIndexed { index, mode ->
                menu.add(0, index, index, labels[index]).isChecked = placement.mode == mode
            }
            menu.setGroupCheckable(0, true, true)
            setOnMenuItemClickListener { item -> selectMode(KeyboardPlacementMode.entries[item.itemId]); true }
            show()
        }
    }

    private fun move(x: Float, y: Float, done: Boolean) {
        if (placement.mode != KeyboardPlacementMode.FLOATING) return
        val freeX = width - safeInsets.left - safeInsets.right - gestureBounds.width()
        val freeY = height - safeInsets.top - safeInsets.bottom - gestureBounds.height()
        update(gesturePlacement.moved(x, y, freeX, freeY), done)
    }

    private fun resize(x: Float, y: Float, done: Boolean) {
        if (keyboard.isPanelExpanded) return
        val available = (width - safeInsets.left - safeInsets.right).coerceAtLeast(1)
        val dx = if (gesturePlacement.mode == KeyboardPlacementMode.RIGHT_HAND) -x else x
        val keyboardHeight = (gestureBounds.height() - dp(48)).coerceAtLeast(1)
        update(gesturePlacement.resized(dx / available, y / keyboardHeight), done)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val floating = placement.mode == KeyboardPlacementMode.FLOATING
        val fullWindowPanel = floating || keyboard.isPanelExpanded
        val offered = MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: dp(NATURAL_IME_VIEWPORT_DP)
        val top = if (fullWindowPanel) safeInsets.top else 0
        // The compact IME window can extend behind the gesture/navigation bar.
        // Keep its controls above that inset while retaining the inset as empty
        // space at the bottom of the host window.
        val bottom = safeInsets.bottom
        val availableWidth = (width - safeInsets.left - safeInsets.right).coerceAtLeast(0)
        val availableHeight = (offered - top - bottom).coerceAtLeast(0)
        // A WRAP_CONTENT IME can be remeasured against its previous collapsed
        // height. Use window bounds for responsive policy, not that feedback.
        val windowHeight = windowHeightCache.resolve(isAttachedToWindow, offered) {
            if (Build.VERSION.SDK_INT >= 30) context.getSystemService(WindowManager::class.java)
                .currentWindowMetrics.bounds.height()
            else dp(resources.configuration.screenHeightDp)
        }
        keyboard.setHostViewportHeight((windowHeight - safeInsets.top - safeInsets.bottom).coerceAtLeast(0))
        val panelWidth = if (minimized) minOf(dp(56), availableWidth)
            else if (keyboard.isPanelExpanded) availableWidth
            else KeyboardPlacementGeometry.width(placement, availableWidth, dp(240))
        surface.measure(MeasureSpec.makeMeasureSpec(panelWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(availableHeight, MeasureSpec.AT_MOST))
        setMeasuredDimension(width, if (fullWindowPanel) offered
            else minOf(offered, surface.measuredHeight + bottom))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val fullWindowPanel = placement.mode == KeyboardPlacementMode.FLOATING || keyboard.isPanelExpanded
        val insetTop = if (fullWindowPanel) safeInsets.top else 0
        val insetBottom = safeInsets.bottom
        val (x, y) = KeyboardPlacementGeometry.position(placement,
            (width - safeInsets.left - safeInsets.right).coerceAtLeast(0),
            (height - insetTop - insetBottom).coerceAtLeast(0), surface.measuredWidth, surface.measuredHeight)
        surface.layout(x + safeInsets.left, y + insetTop,
            x + safeInsets.left + surface.measuredWidth, y + insetTop + surface.measuredHeight)
        onBoundsChanged()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        windowHeightCache.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) windowHeightCache.invalidate()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        cancelPlacementGestures()
        super.onConfigurationChanged(newConfig)
        windowHeightCache.invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) cancelPlacementGestures()
        super.onWindowFocusChanged(hasWindowFocus)
    }

    override fun onDetachedFromWindow() {
        cancelPlacementGestures()
        menu?.dismiss()
        menu = null
        windowHeightCache.invalidate()
        super.onDetachedFromWindow()
    }
    fun release() {
        menu?.dismiss(); menu = null
        onPlacementChanged = {}; onInteraction = {}; onBoundsChanged = {}
        cancelPlacementGestures()
        keyboard.onPlacementRequested = {}
        keyboard.onPanelExpansionChanged = {}
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val NATURAL_IME_VIEWPORT_DP = 420
    }
}

/** Caches the expensive window metrics lookup for one stable attached layout. */
internal class KeyboardWindowHeightCache {
    private var cachedHeight: Int? = null

    fun resolve(attached: Boolean, offeredHeight: Int, readWindowHeight: () -> Int): Int {
        if (!attached) return offeredHeight
        return cachedHeight ?: readWindowHeight().also { cachedHeight = it }
    }

    fun invalidate() {
        cachedHeight = null
    }
}
