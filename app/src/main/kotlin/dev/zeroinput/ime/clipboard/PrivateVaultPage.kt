package dev.zeroinput.ime.clipboard

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.auth.AuthenticationBroker
import dev.zeroinput.ime.concurrency.BoundedExecutors
import dev.zeroinput.security.AuthenticationGrant
import java.util.concurrent.RejectedExecutionException

/** Page-owned foreground lease, bounded worker and cancellable authentication detour. */
abstract class PrivateVaultPage : AppCompatActivity() {
    internal val graph by lazy { (application as ZeroInputApplication).graph }
    protected val vault get() = graph.secureClipboard
    @Volatile protected var generation = -1L
        private set
    protected lateinit var body: LinearLayout
    protected var grant: AuthenticationGrant? = null
    protected var busy = false
    @Volatile protected var deadline = Long.MAX_VALUE
    protected var saveStatusOnExit: Int? = null
    @Volatile private var focused = false
    @Volatile private var ended = false
    private var resumed = false
    private val authenticating get() = authDeadline != Long.MAX_VALUE
    private var returning = false
    private var handle: AuthenticationBroker.RequestHandle? = null
    private var receiveGrant: ((AuthenticationGrant) -> Unit)? = null
    @Volatile private var authDeadline = Long.MAX_VALUE
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val credential = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        receiveAuthentication(if (it.resultCode == RESULT_OK && authenticating && valid())
            AuthenticationGrant.afterSuccessfulSystemAuthentication() else null)
    }
    private val worker = BoundedExecutors.singleThread("private-vault-page", 1)
    private val main = Handler(Looper.getMainLooper())
    private var settings: AutoCloseable? = null
    private var guardSettings: AutoCloseable? = null
    private var departureRegistered = false
    private val departure = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF ||
                intent.getStringExtra("reason") in setOf("homekey", "recentapps")) end()
        }
    }
    private val checkLifetime = object : Runnable {
        override fun run() {
            if (ended) return
            if (!valid()) endExpiredOrRevoked() else main.postDelayed(this, 1_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = ScrollView(this).apply {
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val margin = (16 * resources.displayMetrics.density).toInt()
            setPadding(margin, margin, margin, margin)
        }
        root.addView(body)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        generation = vault.captureGeneration()
        ContextCompat.registerReceiver(this, departure, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        departureRegistered = true
        settings = graph.settings.addChangeListener { end() }
        guardSettings = graph.clipboardGuardPreferences.observe { end() }
        if (savedInstanceState != null || !allowed() || !initialize()) {
            finishWith(if (savedInstanceState != null) R.string.import_interrupted else R.string.import_disabled)
        } else main.post(checkLifetime)
    }

    protected open fun allowed() = graph.settings.secureClipboardEnabled
    protected open fun initialize() = true
    protected abstract fun render()
    protected abstract fun discard()
    protected open fun deadlineMessage(): Int? = null

    private fun available() = !ended && generation == vault.captureGeneration() && allowed() &&
        power?.isInteractive == true && keyguard?.isDeviceLocked == false && keyguard?.isKeyguardLocked == false

    private fun valid(): Boolean {
        val now = SystemClock.elapsedRealtime()
        return now < minOf(deadline, authDeadline) && available()
    }

    private fun endExpiredOrRevoked() {
        val message = deadlineMessage()
        if (message != null && SystemClock.elapsedRealtime() >= deadline && available()) finishWith(message)
        else end()
    }
    protected fun active() = focused && valid()
    protected fun showPage() {
        body.removeAllViews()
        if (!active()) return
        render()
        button(R.string.cancel) { end() }
    }

    protected fun line(text: CharSequence): TextView = TextView(this).apply {
        this.text = text
        textSize = 17f
        isSaveEnabled = false
        body.addView(this)
    }
    protected fun button(label: Int, click: () -> Unit) = button(getString(label), click)
    protected fun button(label: String, click: () -> Unit) {
        body.addView(MaterialButton(this).apply {
            text = label
            isAllCaps = false
            filterTouchesWhenObscured = true
            setOnClickListener {
                if (active() && hasWindowFocus()) click() else endExpiredOrRevoked()
            }
        })
    }

    protected fun authenticate(reviewEndsOnAuthentication: Boolean = false, onGrant: (AuthenticationGrant) -> Unit) {
        if (authenticating || !active()) return
        focused = false
        authDeadline = SystemClock.elapsedRealtime() + 30_000L
        if (reviewEndsOnAuthentication) deadline = Long.MAX_VALUE
        receiveGrant = onGrant
        body.removeAllViews()
        val manager = keyguard
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R && manager?.isDeviceSecure == true) {
            // On older platforms the system credential screen is itself a separate Activity.
            @Suppress("DEPRECATION")
            val intent = manager.createConfirmDeviceCredentialIntent(getString(R.string.unlock_secure_clipboard), null)
            try {
                if (intent != null) credential.launch(intent) else receiveAuthentication(null)
            } catch (_: RuntimeException) { receiveAuthentication(null) }
        } else handle = AuthenticationBroker.requestCancellable(this, callback = ::receiveAuthentication)
    }

    private fun receiveAuthentication(result: AuthenticationGrant?) {
        if (ended || !authenticating) return
        val deliver = receiveGrant ?: return
        receiveGrant = null
        handle = null
        if (result == null || !valid() || SystemClock.elapsedRealtime() >= result.deadlineMillis) {
            finishWith(R.string.authentication_failed)
            return
        }
        // Focus may already have returned when the system delivers its queued result.
        grant = result
        deliver(result)
        authDeadline = Long.MAX_VALUE
        focused = resumed && hasWindowFocus()
        returning = !focused
        showPage()
    }

    protected fun submit(work: () -> Unit, rejected: () -> Unit = { finishWith(R.string.operation_failed) }) {
        try { worker.execute(work) } catch (_: RejectedExecutionException) { rejected() }
    }

    protected fun finishWith(message: Int) {
        if (!ended) {
            saveStatusOnExit = null
            showMessage(message)
        }
        end()
    }

    private fun showMessage(message: Int) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
    }

    protected fun end() {
        if (!ended) {
            ended = true
            focused = false
            grant = null
            receiveGrant = null
            handle?.close()
            handle = null
            main.removeCallbacks(checkLifetime)
            if (::body.isInitialized) body.removeAllViews()
            discard()
            saveStatusOnExit?.let(::showMessage)
            saveStatusOnExit = null
        }
        finish()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::body.isInitialized && hasWindowFocus()) updateFocus(true)
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::body.isInitialized) updateFocus(hasFocus)
    }
    private fun updateFocus(hasFocus: Boolean) {
        val wasFocused = focused
        focused = resumed && hasFocus && !authenticating
        if (focused) {
            returning = false
            if (valid()) showPage() else endExpiredOrRevoked()
        } else {
            body.removeAllViews()
            if (wasFocused && !authenticating && !returning) end()
        }
    }
    override fun onPause() {
        resumed = false
        focused = false
        if (::body.isInitialized) body.removeAllViews()
        if (!authenticating) end()
        super.onPause()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); end() }
    @SuppressLint("MissingSuperCall")
    override fun onSaveInstanceState(outState: Bundle) { outState.clear() }
    override fun onDestroy() {
        end()
        worker.shutdown()
        settings?.close()
        guardSettings?.close()
        if (departureRegistered) unregisterReceiver(departure)
        super.onDestroy()
    }
}
