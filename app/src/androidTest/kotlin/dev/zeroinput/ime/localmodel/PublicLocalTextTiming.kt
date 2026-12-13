package dev.zeroinput.ime.localmodel

import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Available only in a Debug build made with -PpublicLocalTextBenchmark=true. */
internal object PublicLocalTextTiming {
    fun measure(run: () -> String?, record: (LongArray) -> Unit): String? {
        System.loadLibrary("zeroinput_local_inference")
        check(start()) { "A public text probe is already active" }
        val timing: LongArray?
        val answer = try { run() } finally { timing = finish() }
        if (answer != null) record(checkNotNull(timing) { "Missing public text timings" })
        return answer
    }

    fun addMetrics(report: Bundle, name: String, timing: LongArray, submittedNanos: Long? = null) {
        check(timing.size == 7) { "Use the matching public benchmark build" }
        val (load, first, span, tokens) = timing
        val prompt = timing[4]
        val capacity = timing[5]
        check(prompt in 1L..1536L && capacity in 512L..2048L)
        check(capacity % 512L == 0L && capacity - prompt in 256L..767L)
        report.putLong("${name}_prompt_tokens", prompt)
        report.putLong("${name}_context_tokens", capacity)
        check(load > 0 && first >= load && tokens in 1L..256L)
        check(if (tokens == 1L) span == 0L else span > 0L)
        if (submittedNanos != null) {
            // Only durations leave the probe. This includes the store's per-request file verification.
            val beforeLoad = Math.subtractExact(timing[6], submittedNanos)
            check(beforeLoad >= 0)
            report.putLong("${name}_before_load_us", beforeLoad / 1_000)
            report.putLong("${name}_request_to_first_token_us", Math.addExact(beforeLoad, first) / 1_000)
        }
        report.putLong("${name}_load_us", load / 1_000)
        report.putLong("${name}_first_token_us", first / 1_000)
        report.putLong("${name}_decode_span_us", span / 1_000)
        report.putLong("${name}_output_tokens", tokens)
        if (tokens > 1L) report.putDouble("${name}_tokens_per_second", (tokens - 1L) * 1e9 / span)
    }

    external fun nowNanos(): Long
    external fun start(): Boolean
    external fun finish(): LongArray?
}

internal fun <T> samplePublicModel(name: String, run: (Bundle) -> T): T {
    val report = Bundle()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val power = instrumentation.targetContext.getSystemService(PowerManager::class.java)
    fun thermal() = if (Build.VERSION.SDK_INT >= 29) power?.currentThermalStatus ?: -1 else -1
    val initialThermal = thermal()
    var peakThermal = initialThermal
    val baseline = processPssKiB()
    val finished = CountDownLatch(1)
    var peak = baseline
    var samples = 0
    val sampler = thread(name = "public-model-memory-probe", isDaemon = true) {
        while (!finished.await(200, TimeUnit.MILLISECONDS)) {
            peak = maxOf(peak, processPssKiB())
            peakThermal = maxOf(peakThermal, thermal())
            samples++
        }
    }
    val start = SystemClock.elapsedRealtime()
    val (result, elapsed) = try {
        val result = run(report)
        result to (SystemClock.elapsedRealtime() - start)
    } finally {
        finished.countDown()
        sampler.join(2_000)
        check(!sampler.isAlive) { "Public model memory probe did not stop" }
    }
    val after = processPssKiB()
    val finalThermal = thermal()
    instrumentation.sendStatus(0, report.apply {
        if (initialThermal >= 0) {
            putInt("${name}_thermal_before", initialThermal)
            putInt("${name}_thermal_peak", maxOf(peakThermal, finalThermal))
            putInt("${name}_thermal_after", finalThermal)
        }
        putLong("${name}_ms", elapsed)
        putInt("${name}_pss_kb", after)
        putInt("${name}_baseline_pss_kib", baseline)
        putInt("${name}_peak_sampled_pss_kib", maxOf(peak, after))
        putInt("${name}_inference_pss_samples", samples)
    })
    return result
}

private fun processPssKiB(): Int = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss
