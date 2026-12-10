package dev.zeroinput.ime.clipboard

import android.os.SystemClock
import android.widget.SeekBar
import dev.zeroinput.ime.R
import dev.zeroinput.ime.clipboardguard.ClipboardClearResult
import dev.zeroinput.userdata.ClipboardFullException

class ForegroundClipboardImportActivity : PrivateVaultPage() {
    private var sample: VaultImportSample? = null
    private var observation = 0L
    private var range = intArrayOf()
    private var start = 0
    private var stop = 0
    private var unavailable = false
    private var reading = false

    override fun allowed() = super.allowed() && graph.clipboardGuardPreferences.options.foregroundImport
    override fun deadlineMessage() = if (reading) R.string.import_read_timeout else null

    override fun render() {
        line(getString(R.string.import_title))
        val current = sample
        when {
            busy -> line(getString(R.string.import_working))
            current == null -> {
                if (unavailable) line(getString(R.string.import_unavailable))
                button(R.string.import_read, ::read)
            }
            grant == null -> {
                line(resources.getQuantityString(R.plurals.clipboard_import_received, current.text.size, current.text.size))
                button(R.string.clipboard_import_authenticate) {
                    authenticate(reviewEndsOnAuthentication = true) { deadline = it.deadlineMillis }
                }
            }
            else -> showSelection(current)
        }
    }

    private fun read() {
        if (busy || sample != null) return
        busy = true
        reading = true
        unavailable = false
        observation = graph.clipboardGuard.observationVersion()
        val permit = ImportReadPermit(SystemClock::elapsedRealtime, ::active)
        deadline = permit.deadline
        val reader = ForegroundClipboardImportReader(this)
        showPage()
        submit({
            val acquired = reader.read(permit)
            val reviewDeadline = SystemClock.elapsedRealtime() + 30_000L
            runOnUiThread {
                if (!permit.current()) {
                    acquired?.close()
                    return@runOnUiThread
                }
                busy = false
                reading = false
                if (acquired == null) {
                    unavailable = true
                    deadline = Long.MAX_VALUE
                } else {
                    sample = acquired
                    deadline = reviewDeadline
                }
                showPage()
            }
        })
    }

    private fun showSelection(current: VaultImportSample) {
        if (range.isEmpty()) {
            range = clipboardBoundaries(current.text)
            stop = range.lastIndex
        }
        val preview = line(String(current.text, range[start], range[stop] - range[start]))
        fun update() { preview.text = String(current.text, range[start], range[stop] - range[start]) }
        slider(R.string.import_start, start, range.lastIndex - 1) {
            start = it.coerceAtMost(stop - 1)
            update()
            start
        }
        slider(R.string.import_end, stop - 1, range.lastIndex - 1) {
            stop = (it + 1).coerceAtLeast(start + 1)
            update()
            stop - 1
        }
        button(R.string.save) { save(false) }
        if (!graph.clipboardGuardPreferences.options.authenticate) {
            line(getString(R.string.import_race))
            button(R.string.import_save_clear) { save(true) }
        }
    }

    private fun slider(label: Int, index: Int, limit: Int, change: (Int) -> Int) {
        line(getString(label))
        body.addView(SeekBar(this).apply {
            max = limit
            progress = index
            contentDescription = getString(label)
            filterTouchesWhenObscured = true
            minimumHeight = (48 * resources.displayMetrics.density).toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(view: SeekBar, value: Int, fromUser: Boolean) {
                    if (fromUser && active()) view.progress = change(value)
                }
                override fun onStartTrackingTouch(view: SeekBar) = Unit
                override fun onStopTrackingTouch(view: SeekBar) = Unit
            })
        })
    }

    private fun save(clear: Boolean) {
        val current = sample ?: return
        val authorization = grant ?: return
        if (busy || clear && graph.clipboardGuardPreferences.options.authenticate) return
        val chars = current.text.copyOfRange(range[start], range[stop])
        if (chars.all(Char::isWhitespace)) {
            chars.fill('\u0000')
            android.widget.Toast.makeText(this, R.string.import_empty_range, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        grant = null
        busy = true
        saveStatusOnExit = R.string.import_save_unknown
        val stamp = current.timestamp
        discard()
        showPage()
        submit({
            val message = try {
                vault.add("", chars, authorization, generation, ::active)
                R.string.clipboard_import_saved
            } catch (_: ClipboardFullException) {
                R.string.import_full
            } catch (_: Exception) { R.string.import_save_unknown }
            finally { chars.fill('\u0000') }
            runOnUiThread {
                if (message == R.string.clipboard_import_saved && clear && active()) {
                    saveStatusOnExit = R.string.clipboard_import_saved
                    graph.clipboardGuard.clearSavedImport(stamp, observation, ::active) {
                        finishWith(when (it) {
                            ClipboardClearResult.CLEARED -> R.string.import_clear_tried
                            ClipboardClearResult.FAILED -> R.string.import_clear_failed
                            ClipboardClearResult.BUSY -> R.string.import_clear_busy
                            else -> R.string.import_clear_skipped
                        })
                    }
                } else finishWith(if (message == R.string.clipboard_import_saved && clear) R.string.import_clear_skipped else message)
            }
        }, { chars.fill('\u0000'); finishWith(R.string.operation_failed) })
    }

    override fun discard() {
        sample?.close()
        sample = null
        range = intArrayOf()
        start = 0
        stop = 0
    }
}
