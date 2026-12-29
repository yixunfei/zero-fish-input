package dev.zeroinput.security.message

import java.security.SecureRandom
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal class JweHeader private constructor(
    val mode: MessageCredentialMode,
    private val salt: ByteArray = ByteArray(0),
    val iterations: Int = 0,
) {
    val direct: Boolean get() = mode == MessageCredentialMode.RANDOM_KEY

    fun sameParameters(other: JweHeader): Boolean =
        mode == other.mode && iterations == other.iterations && salt.contentEquals(other.salt)

    fun bytes(): ByteArray = JSONObject().apply {
        put("alg", if (direct) DIRECT else PBES2)
        put("enc", A256GCM)
        if (!direct) {
            put("p2s", JweText.encode(salt))
            put("p2c", iterations)
        }
    }.toString().toByteArray(Charsets.US_ASCII)

    /** RFC 7518 section 4.8.1.1 binds the exact algorithm identifier into the salt. */
    fun pbkdfSalt(): ByteArray = PBES2.toByteArray(Charsets.US_ASCII) + 0.toByte() + salt

    companion object {
        private const val DIRECT = "dir"
        private const val PBES2 = "PBES2-HS512+A256KW"
        private const val A256GCM = "A256GCM"
        private const val ITERATIONS = 220_000
        private const val MAX_ITERATIONS = 300_000

        fun forEncryption(mode: MessageCredentialMode, random: SecureRandom): JweHeader = when (mode) {
            MessageCredentialMode.RANDOM_KEY -> JweHeader(mode)
            MessageCredentialMode.PASSPHRASE -> JweHeader(mode, ByteArray(16).also(random::nextBytes), ITERATIONS)
            else -> throw MessageFailure()
        }

        fun parse(bytes: ByteArray): JweHeader {
            // These four fields need only literal ASCII strings and an unsigned decimal.
            // Exclude Android JSONTokener's comment syntax, escapes and non-JSON whitespace.
            if (bytes.any {
                val c = it.toInt().toChar()
                c in "/#\\" || c !in ' '..'~' && c !in "\r\n\t"
            }) throw MessageFailure()
            return try { readObject(JSONTokener(String(bytes, Charsets.US_ASCII))) }
            catch (_: JSONException) { throw MessageFailure() }
        }

        private fun readObject(input: JSONTokener): JweHeader {
            // A JSONObject created from untrusted input can silently overwrite duplicate keys.
            val seen = mutableSetOf<String>()
            var algorithm: String? = null
            var salt: ByteArray? = null
            var iterations: Int? = null
            if (input.nextClean() != '{') throw MessageFailure()
            while (true) {
                val name = input.quoted()
                if (!seen.add(name) || input.nextClean() != ':') throw MessageFailure()
                when (name) {
                    "alg" -> algorithm = input.quoted()
                    "enc" -> if (input.quoted() != A256GCM) throw MessageFailure()
                    "p2s" -> salt = JweText.decode(input.quoted(), 8, 64)
                    "p2c" -> iterations = input.iterations()
                    else -> throw MessageFailure()
                }
                when (input.nextClean()) {
                    '}' -> break
                    ',' -> continue
                    else -> throw MessageFailure()
                }
            }
            if ("enc" !in seen || input.nextClean() != '\u0000') throw MessageFailure()
            return when {
                algorithm == DIRECT && salt == null && iterations == null -> JweHeader(MessageCredentialMode.RANDOM_KEY)
                algorithm == PBES2 && salt != null && iterations != null ->
                    JweHeader(MessageCredentialMode.PASSPHRASE, salt, iterations)
                else -> throw MessageFailure()
            }
        }

        private fun JSONTokener.quoted(): String {
            if (nextClean() != '"') throw MessageFailure()
            return nextString('"')
        }

        private fun JSONTokener.iterations(): Int {
            var digit = nextClean()
            if (digit !in '1'..'9') throw MessageFailure()
            var value = 0
            do {
                value = value * 10 + (digit - '0')
                if (value > MAX_ITERATIONS) throw MessageFailure()
                digit = next()
            } while (digit in '0'..'9')
            if (value < 1000 || digit == '\u0000') throw MessageFailure()
            back()
            return value
        }
    }
}
