package dev.zeroinput.ime.ai.program

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.ai.AiStandalonePolicy
import dev.zeroinput.ime.input.isPrivateDraftDeviceAvailable
import dev.zeroinput.program.LocalProgram
import dev.zeroinput.program.LocalProgram.Mode
import dev.zeroinput.program.LocalProgram.Outcome
import java.lang.ref.WeakReference

class AiLocalProgramActivity : AppCompatActivity() {
    private val graph get() = (application as ZeroInputApplication).graph
    private lateinit var panel: AiLocalProgramView
    private var resumed = false
    private var deviceAvailable = false
    private var ownerGeneration = UNBOUND
    private var request: LocalProgramWorker.Request? = null
    private var settingsObserver: AutoCloseable? = null
    private var configurationObserver: AutoCloseable? = null
    private var availabilityObserver: AutoCloseable? = null
    private val rebindAfterPolicyChange = Runnable {
        if (resumed) {
            ownerGeneration = graph.aiDataGeneration.current()
            refresh()
        }
    }
    private val deadline = Runnable {
        if (request?.settled == false) stop(R.string.ai_local_timeout)
    }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                deviceAvailable = false
                clearWorkspace()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent = Intent()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        panel = AiLocalProgramView(this)
        setContentView(panel)
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        panel.bind(
            onBack = ::finish,
            onExample = {
                if (allowed()) panel.example()
            },
            onSubmit = ::submit,
            onStop = { stop(R.string.ai_local_stopped) },
            onEdit = {
                if (request != null) stop() else panel.show(null)
            },
        )
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        settingsObserver = graph.settings.addChangeListener(::policyChanged)
        configurationObserver = graph.observeAiConfiguration(::policyChanged)
        val owner = WeakReference(this)
        availabilityObserver = graph.observeAiAvailability {
            main.post { owner.get()?.availabilityChanged() }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        deviceAvailable = checkDevice()
        ownerGeneration = graph.aiDataGeneration.current()
        refresh()
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(rebindAfterPolicyChange)
        clearWorkspace()
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(screenOff)
        settingsObserver?.close()
        configurationObserver?.close()
        availabilityObserver?.close()
        settingsObserver = null
        configurationObserver = null
        availabilityObserver = null
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(Intent())
        clearWorkspace()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!::panel.isInitialized) return
        if (hasFocus) {
            deviceAvailable = checkDevice()
            if (resumed && !graph.aiDataGeneration.isCurrent(ownerGeneration)) clearWorkspace()
            refresh()
        } else {
            stop(if (request == null) null else R.string.ai_local_stopped)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.clear()
    }

    private fun policyChanged() {
        if (Looper.myLooper() == Looper.getMainLooper()) revokePolicy()
        else {
            val owner = WeakReference(this)
            main.post { owner.get()?.revokePolicy() }
        }
    }

    private fun availabilityChanged() {
        if (!resumed || isFinishing || isDestroyed || !hasWindowFocus()) return
        deviceAvailable = deviceAvailable && checkDevice()
        if (eligible()) refresh() else resetWorkspace()
    }

    private fun revokePolicy() {
        if (!resumed) return
        ownerGeneration = UNBOUND
        resetWorkspace()
        // SharedPreferences doesn't order the page observer relative to the graph's revocation.
        main.removeCallbacks(rebindAfterPolicyChange)
        main.post(rebindAfterPolicyChange)
    }

    private fun eligible(): Boolean = resumed && hasWindowFocus() && !isFinishing &&
        graph.aiDataGeneration.isCurrent(ownerGeneration) && graph.aiConfigurationSnapshot()?.enabled == true &&
        AiStandalonePolicy.allows(graph.settings.learningEnabled, graph.settings.incognitoMode, deviceAvailable)

    private fun checkDevice() = isPrivateDraftDeviceAvailable(this) &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    private fun allowed() = eligible() && checkDevice()

    private fun submit(mode: Mode) {
        if (request != null || !allowed()) return
        val (source, parameters) = panel.inputs()
        val pending = LocalProgramWorker.Request()
        val guard = graph.aiDataGeneration
        val generation = ownerGeneration
        val owner = WeakReference(this)
        if (!LocalProgramWorker.submit(pending, source, parameters, mode, { guard.isCurrent(generation) }) { outcome ->
                main.post { owner.get()?.deliver(pending, outcome) }
            }) {
            panel.show(R.string.ai_local_busy)
            return
        }
        request = pending
        panel.show(R.string.ai_local_running)
        refresh()
        main.postDelayed(deadline, LocalProgram.TIMEOUT_MILLIS)
    }

    private fun deliver(pending: LocalProgramWorker.Request, outcome: Outcome) {
        if (request !== pending || pending.isStopped()) return
        if (!allowed()) {
            clearWorkspace()
            return
        }
        stop()
        panel.show(outcome)
    }

    private fun clearWorkspace() {
        ownerGeneration = if (resumed) graph.aiDataGeneration.current() else UNBOUND
        resetWorkspace()
    }

    private fun resetWorkspace() {
        stop()
        panel.clearInputs()
    }

    private fun stop(status: Int? = null) {
        request?.stop()
        request = null
        main.removeCallbacks(deadline)
        panel.show(status)
        refresh()
    }

    private fun refresh() {
        panel.controls(eligible(), request != null)
    }

    private companion object {
        const val UNBOUND = -1L
        val main = Handler(Looper.getMainLooper())
    }
}
