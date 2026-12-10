package dev.zeroinput.ime.localmodel

import android.os.Bundle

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

    fun addMetrics(report: Bundle, name: String, timing: LongArray) {
        val (load, first, span, tokens) = timing
        check(load > 0 && first >= load && tokens in 1L..256L)
        check(if (tokens == 1L) span == 0L else span > 0L)
        report.putLong("${name}_load_us", load / 1_000)
        report.putLong("${name}_first_token_us", first / 1_000)
        report.putLong("${name}_decode_span_us", span / 1_000)
        report.putLong("${name}_output_tokens", tokens)
        if (tokens > 1L) report.putDouble("${name}_tokens_per_second", (tokens - 1L) * 1e9 / span)
    }

    private external fun start(): Boolean
    private external fun finish(): LongArray?
}
