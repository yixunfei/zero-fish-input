package dev.zeroinput.ime.settings

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ime.R
import dev.zeroinput.userdata.SecureClipboardMetadata

internal class SecureClipboardManagerView(context: Context) : LinearLayout(context) {
    var onAssembleRequested: () -> Unit = {}
    var onBackRequested: () -> Unit = {}
    var onAddRequested: () -> Unit = {}
    var onEnableRequested: () -> Unit = {}
    var onDeleteRequested: (SecureClipboardMetadata) -> Unit = {}
    var onReloadRequested: () -> Unit = {}

    private val adapter = SecureClipboardAdapter { onDeleteRequested(it) }
    private val toolbar = createToolbar()
    private val assemble = MaterialButton(context).apply {
        setText(R.string.assembly_title)
        isAllCaps = false
        filterTouchesWhenObscured = true
        setOnClickListener { onAssembleRequested() }
    }
    private val list = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = this@SecureClipboardManagerView.adapter
        itemAnimator = null
        layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
    private val stateText = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 16f
    }
    private val enableButton = MaterialButton(context).apply {
        text = context.getString(R.string.enable_secure_clipboard)
        isAllCaps = false
        letterSpacing = 0f
        setOnClickListener { onEnableRequested() }
        filterTouchesWhenObscured = true
    }
    private val reloadButton = MaterialButton(context).apply {
        setText(R.string.management_reload)
        isAllCaps = false
        minHeight = dp(48)
        filterTouchesWhenObscured = true
        setOnClickListener { onReloadRequested() }
        visibility = View.GONE
    }
    private val stateContent = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(16), dp(16), dp(16))
        addView(stateText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(enableButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        addView(reloadButton, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }
    private val state = android.widget.ScrollView(context).apply {
        isFillViewport = true
        addView(stateContent)
    }

    init {
        orientation = VERTICAL
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, dp(56)))
        addView(assemble, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(FrameLayout(context).apply {
            addView(list)
            addView(state, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        renderLoading()
    }

    fun renderLoading() {
        clearItemsImmediately()
        stateText.setText(R.string.authenticating)
        state.visibility = View.VISIBLE
        enableButton.visibility = View.GONE
        reloadButton.visibility = View.GONE
        list.visibility = View.GONE
        toolbar.menu.findItem(MENU_ADD)?.isVisible = false
    }

    fun renderDisabled() {
        clearItemsImmediately()
        stateText.setText(R.string.secure_clipboard_disabled)
        state.visibility = View.VISIBLE
        enableButton.visibility = View.VISIBLE
        reloadButton.visibility = View.GONE
        list.visibility = View.GONE
        toolbar.menu.findItem(MENU_ADD)?.isVisible = false
    }

    fun renderEntries(items: List<SecureClipboardMetadata>) {
        // Retire the previous authenticated rows before ListAdapter can schedule an async diff.
        if (adapter.itemCount != 0) clearItemsImmediately()
        assemble.visibility = if (items.isEmpty()) GONE else VISIBLE
        if (items.isNotEmpty()) adapter.submitList(items)
        val isEmpty = items.isEmpty()
        stateText.setText(R.string.secure_clipboard_empty)
        state.visibility = if (isEmpty) View.VISIBLE else View.GONE
        enableButton.visibility = View.GONE
        reloadButton.visibility = View.GONE
        list.visibility = if (isEmpty) View.GONE else View.VISIBLE
        toolbar.menu.findItem(MENU_ADD)?.isVisible = true
    }

    fun clearMetadata() {
        clearItemsImmediately()
        stateText.setText(R.string.secure_clipboard_locked)
        state.visibility = View.VISIBLE
        enableButton.visibility = View.GONE
        reloadButton.visibility = View.GONE
        list.visibility = View.GONE
    }

    fun setActionsEnabled(enabled: Boolean) {
        assemble.isEnabled = enabled
        toolbar.menu.findItem(MENU_ADD)?.isEnabled = enabled
        enableButton.isEnabled = enabled
        reloadButton.isEnabled = enabled
    }

    fun renderFailure(resource: Int) {
        clearMetadata()
        stateText.setText(resource)
        stateText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        reloadButton.visibility = View.VISIBLE
        toolbar.menu.findItem(MENU_ADD)?.isVisible = false
    }

    private fun clearItemsImmediately() {
        assemble.visibility = GONE
        // Detach so RecyclerView drops attached and cached holders now; scrub
        // recycled holders before clearing the pool, then restore the adapter.
        list.adapter = null
        adapter.submitList(null)
        list.recycledViewPool.clear()
        list.adapter = adapter
    }

    private fun createToolbar() = MaterialToolbar(context).apply {
        title = context.getString(R.string.secure_clipboard)
        setNavigationIcon(R.drawable.ic_arrow_back)
        navigationContentDescription = context.getString(R.string.navigate_up)
        setNavigationOnClickListener { onBackRequested() }
        menu.add(0, MENU_ADD, 0, R.string.add_secure_item).apply {
            setIcon(R.drawable.ic_add)
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        setOnMenuItemClickListener {
            when (it.itemId) {
                MENU_ADD -> onAddRequested()
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MENU_ADD = 1
    }
}
