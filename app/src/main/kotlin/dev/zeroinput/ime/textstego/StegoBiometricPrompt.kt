package dev.zeroinput.ime.textstego

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import androidx.annotation.RequiresApi
import dev.zeroinput.ime.R
import dev.zeroinput.security.message.LocalMessageKey
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Mac

/** The host closes the prompt with its workspace. The callback can consume only the original MAC. */
internal class StegoBiometricPrompt(context: Context, private val main: Handler,
                                    private val worker: Executor = StegoSourceWorker.executor,
                                    private val beginKey: (Boolean) -> Mac? = LocalMessageKey::begin,
                                    complete: ((Mac?) -> Unit)?) : AutoCloseable {
    private val app = context.applicationContext
    private val signal = CancellationSignal()
    private val complete = AtomicReference(complete)

    fun start(encrypt: Boolean, current: () -> Boolean) {
        try {
            worker.execute {
                var fatal: Error? = null
                val mac = try { if (signal.isCanceled) null else beginKey(encrypt) }
                    catch (error: Error) { fatal = error; null }
                    catch (_: Exception) { null }
                val posted = main.post {
                    if (signal.isCanceled || !current()) { close(); return@post }
                    try {
                        when {
                            fatal != null || mac == null -> finish(null)
                            Build.VERSION.SDK_INT >= 28 -> prompt(mac)
                            else -> fingerprint(mac)
                        }
                    } catch (error: Throwable) {
                        finish(null)
                        if (error !is Exception) throw error
                    }
                }
                // The completion owner is bound to the main Looper. If it has quit,
                // cancel the one-use authentication instead of calling UI state off-thread.
                if (!posted) close()
                fatal?.let { throw it }
            }
        } catch (_: RejectedExecutionException) { finish(null) }
    }

    @RequiresApi(28)
    private fun prompt(mac: Mac) {
        val executor = Executor { main.post(it) }
        val builder = BiometricPrompt.Builder(app).setTitle(app.getString(R.string.stego_local_mode))
            .setNegativeButton(app.getString(android.R.string.cancel), executor) { _, _ -> finish(null) }
        if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        builder.build().authenticate(BiometricPrompt.CryptoObject(mac), signal, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = finish(null)
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                    finish(result.cryptoObject?.mac?.takeIf { it === mac })
            })
    }

    @Suppress("DEPRECATION")
    private fun fingerprint(mac: Mac) {
        val sensor = app.getSystemService(FingerprintManager::class.java) ?: return finish(null)
        sensor.authenticate(FingerprintManager.CryptoObject(mac), signal, 0,
            object : FingerprintManager.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = finish(null)
                override fun onAuthenticationSucceeded(result: FingerprintManager.AuthenticationResult) =
                    finish(result.cryptoObject?.mac?.takeIf { it === mac })
            }, main)
    }

    private fun finish(mac: Mac?) {
        val callback = complete.getAndSet(null) ?: return
        callback(mac)
    }

    override fun close() { complete.set(null); signal.cancel() }
}
