package dev.zeroinput.ime.ai

import android.app.KeyguardManager
import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.*
import android.graphics.Bitmap
import android.os.*
import android.service.voice.VoiceInteractionSession
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import dev.zeroinput.ai.api.*
import dev.zeroinput.ime.R
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.settings.MainActivity
import dev.zeroinput.userdata.AiConfiguration
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal fun nativeAssistantReadiness(config: AiConfiguration?, readFailed: Boolean = false) = when {
    readFailed || config == null -> NativeAssistantReadiness.FAILED
    !config.enabled -> NativeAssistantReadiness.DISABLED
    !config.networkAllowed -> NativeAssistantReadiness.OFFLINE
    !config.hasActiveKey() || config.activeModel().isBlank() -> NativeAssistantReadiness.UNCONFIGURED
    else -> NativeAssistantReadiness.READY
}

/** A fresh, user-authored text request only. No assist data is read, retained or forwarded. */
internal class AiNativeSession(private val appContext: Context) : VoiceInteractionSession(appContext) {
    private val graph get() = (appContext.applicationContext as ZeroInputApplication).graph
    private val main = Handler(Looper.getMainLooper())
    private val visible = AtomicBoolean()
    private val generation = AtomicLong()
    private var dataToken = -1L
    private var panel: AiNativePromptView? = null
    private var configObserver: AutoCloseable? = null
    private var settingsObserver: AutoCloseable? = null
    private var registered = false
    private var pending = false
    private var availability = NativeAssistantReadiness.LOADING
    private val coordinator by lazy {
        val composition = graph
        AiCoordinator(OpenAiCompatibleProvider({ composition.aiConfigurationSnapshot() ?: AiConfiguration() },
            composition.aiExecutor, composition.aiCancellationExecutor, credentialReader = composition::resolveAiCredentials))
    }
    private val lockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { if (intent?.action == Intent.ACTION_SCREEN_OFF) { clear(); finish() } }
    }
    init { setTheme(R.style.Theme_ZeroInput_PrivateImport) }
    override fun onCreate() {
        super.onCreate(); setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
        window.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        ContextCompat.registerReceiver(appContext, lockReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED); registered = true
    }
    override fun onCreateContentView(): View = AiNativePromptView(context).also { view ->
        panel = view; view.onSend = ::send
        view.readiness(availability)
        view.running(pending)
        view.onStop = { generation.incrementAndGet(); coordinator.invalidate(); pending = false; view.running(false); view.status(R.string.ai_run_stopped); ready() }
        view.onFull = { open(Intent(appContext, AiAssistantActivity::class.java), R.string.ai_native_chat_unavailable) }
        view.onSettings = {
            val extra = if (availability == NativeAssistantReadiness.DISABLED) MainActivity.EXTRA_AI_SWITCH
                else MainActivity.EXTRA_AI_SETTINGS
            open(Intent(appContext, MainActivity::class.java).putExtra(extra, true), R.string.ai_native_settings_unavailable)
        }
    }
    private fun open(destination: Intent, failure: Int) {
        if (!allowed()) return
        try {
            startAssistantActivity(destination)
        } catch (_: RuntimeException) {
            if (allowed()) panel?.status(failure)
            return
        }
        clear()
        finish()
    }
    override fun onShow(args: Bundle?, showFlags: Int) {
        clear(); super.onShow(Bundle.EMPTY, 0)
        setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
        visible.set(true); dataToken = graph.aiDataGeneration.current()
        if (!allowed()) { clear(); finish(); return }
        configObserver = graph.observeAiConfiguration { main.post { clear(); finish() } }
        settingsObserver = graph.settings.addChangeListener { main.post { clear(); finish() } }
        val token = generation.get()
        val weak = WeakReference(this); val handler = main
        graph.readAiConfiguration { result ->
            val failed = result.isFailure
            handler.post {
                weak.get()?.let { if (it.generation.get() == token && it.allowed()) it.ready(failed) }
            }
        }
    }
    private fun allowed() = visible.get() && graph.aiDataGeneration.isCurrent(dataToken) &&
        AiStandalonePolicy.allows(graph.settings.learningEnabled, graph.settings.incognitoMode,
            !appContext.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
    private fun ready(readFailed: Boolean = false) {
        val next = nativeAssistantReadiness(graph.aiConfigurationSnapshot(), readFailed)
        if (availability == next) return
        availability = next
        panel?.readiness(next)
    }
    private fun send(text: String) {
        if (!allowed() || pending || availability != NativeAssistantReadiness.READY || text.isBlank()) return
        val config = graph.aiConfigurationSnapshot()
        if (config == null || nativeAssistantReadiness(config) != NativeAssistantReadiness.READY) {
            ready()
            return
        }
        val token = generation.incrementAndGet(); val weak = WeakReference(this); val handler = main
        pending = true; panel?.result(""); panel?.running(true); panel?.status(R.string.ai_run_running)
        try {
            coordinator.submit(AiRequest(null, AiAction.ASK, text), AiStandalonePolicy.generationPolicy(config, true)) { event ->
                if (event !is AiStreamEvent.Delta && event != AiStreamEvent.Started) {
                    handler.post { weak.get()?.receive(token, event) }
                }
            }
        } catch (_: Exception) { pending = false; panel?.running(false); panel?.status(R.string.ai_run_failed); ready() }
    }
    private fun receive(token: Long, event: AiStreamEvent) {
        if (!pending || generation.get() != token || !allowed()) return
        when (event) {
            is AiStreamEvent.Completed -> {
                val answer = AiThinkingText.completed(event)?.text
                pending = false
                panel?.running(false)
                panel?.result(answer.orEmpty())
                panel?.status(if (answer == null) R.string.ai_run_failed else R.string.ai_run_finished)
                ready()
            }
            is AiStreamEvent.Failed, AiStreamEvent.Cancelled -> { pending = false; panel?.running(false); panel?.status(R.string.ai_run_failed); ready() }
            else -> Unit
        }
    }
    private fun clear() {
        visible.set(false); generation.incrementAndGet(); dataToken = -1; coordinator.invalidate(); pending = false
        availability = NativeAssistantReadiness.LOADING
        configObserver?.close(); configObserver = null; settingsObserver?.close(); settingsObserver = null; panel?.clear()
    }
    override fun onHide() { clear(); super.onHide() }
    override fun onLockscreenShown() { clear(); finish() }
    override fun onDestroy() {
        clear(); coordinator.close(); panel = null
        if (registered) { appContext.unregisterReceiver(lockReceiver); registered = false }; super.onDestroy()
    }
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) = Unit
    override fun onHandleAssist(state: AssistState) = Unit
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onHandleAssistSecondary(data: Bundle?, structure: AssistStructure?, content: AssistContent?, index: Int, count: Int) = Unit
    override fun onHandleScreenshot(screenshot: Bitmap?) = Unit
}
