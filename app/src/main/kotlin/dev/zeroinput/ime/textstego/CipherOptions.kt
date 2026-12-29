package dev.zeroinput.ime.textstego

import dev.zeroinput.ime.R
import dev.zeroinput.ime.input.exactUtf8ByteLength
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.ime.ui.KeyboardAction
import dev.zeroinput.security.message.*
import java.nio.CharBuffer

/** Literal input, separate from the conversion engine. A rejected edit must never shorten a key silently. */
internal class CipherCredential {
    private val chars = CharArray(MessageLimits.CREDENTIAL_BYTES)
    private var size = 0
    private var bytes = 0
    var blocked = false
        private set

    fun edit(action: KeyboardAction) {
        when (action) {
            is KeyboardAction.Text -> append(action.value)
            is KeyboardAction.LiteralText -> append(action.value)
            is KeyboardAction.PairedText -> append(action.opening + action.closing)
            KeyboardAction.Space -> append(" ")
            KeyboardAction.Backspace -> when {
                blocked -> blocked = false
                size > 0 -> {
                    val next = Character.offsetByCodePoints(chars, 0, size, size, -1)
                    chars.fill('\u0000', next, size)
                    size = next
                    bytes = requireNotNull(exactUtf8ByteLength(value()))
                }
            }
            else -> Unit
        }
    }

    private fun append(input: String) {
        if (blocked) return
        val count = exactUtf8ByteLength(input)
        if (count == null || count > chars.size - bytes || '\u0000' in input) {
            blocked = true
            return
        }
        input.toCharArray(chars, size)
        size += input.length
        bytes += count
    }

    fun generated(key: CharArray) {
        clear()
        key.copyInto(chars)
        bytes = key.size
        size = key.size
    }

    fun value(): CharSequence = CharBuffer.wrap(chars, 0, size)
    fun copy() = chars.copyOf(size)
    fun clear() {
        chars.fill('\u0000')
        size = 0
        bytes = 0
        blocked = false
    }
}

internal class CipherOptions(use: CipherFileUse? = null) {
    var format = use?.format ?: CipherFormat.ENHANCED
    var decrypt = use?.decrypt ?: false
    var mode = use?.mode ?: MessageCredentialMode.PASSPHRASE
    var keyBits = 256
    val layers = StegoOptions()
    var suite = XianyuSuite.AES
    val random get() = mode == MessageCredentialMode.RANDOM_KEY || mode == MessageCredentialMode.RANDOM_KEY_FILE
    val kdf get() = when (format) {
        CipherFormat.ENHANCED -> if (mode.password) layers.kdf else MessageKdf.NONE
        CipherFormat.XIANYU -> layers.kdf
        CipherFormat.JWE -> MessageKdf.NONE
    }
    val cost get() = if (decrypt || kdf == MessageKdf.NONE) "" else
        "Argon2id · " + kdf.memoryKiB / 1024 + " MiB × " + kdf.iterations
    val algorithms get() = when (format) {
        CipherFormat.ENHANCED -> layers.stages.joinToString(" → ") { StegoOptions.label(it) }
        CipherFormat.JWE -> "AES-256-GCM"
        CipherFormat.XIANYU -> suite.label
    }

    fun chooseAlgorithms(dialogs: StegoOptionsDialog, changed: () -> Unit) {
        if (decrypt || format == CipherFormat.JWE) return
        if (format == CipherFormat.XIANYU) {
            val suites = XianyuSuite.entries
            dialogs.choose(R.string.cipher_algorithms_title, suites.map { it.label }) {
                suite = suites[it]
                changed()
            }
            return
        }
        dialogs.choose(R.string.cipher_algorithms_title, presets.map { stages ->
            stages.joinToString(" → ") { StegoOptions.label(it) }
        }) {
            layers.stages = presets[it]
            changed()
        }
    }

    companion object {
        val bits = listOf(256, 512, 1024, 2048)
        val presets = MessageCipher.entries.map { listOf(MessageStage(it)) } + listOf(
            listOf(MessageCipher.AES, MessageCipher.XCHACHA20),
            listOf(MessageCipher.AES, MessageCipher.TWOFISH),
            listOf(MessageCipher.AES, MessageCipher.CAMELLIA),
            listOf(MessageCipher.AES, MessageCipher.TWOFISH, MessageCipher.CAMELLIA),
            listOf(MessageCipher.SM4, MessageCipher.AES),
            MessageCipher.entries.toList(),
        ).map { chain -> chain.map(::MessageStage) }
    }
}
