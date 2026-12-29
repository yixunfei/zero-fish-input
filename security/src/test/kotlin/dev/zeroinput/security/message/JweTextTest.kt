package dev.zeroinput.security.message

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JweTextTest {
    private val plain = "  公开测试\r\n e\u0301 👩‍💻 ".toCharArray()
    private fun raw(count: Int = 32, offset: Int = 0) = Base64.getUrlEncoder()
        .withoutPadding().encodeToString(ByteArray(count) { (it + offset).toByte() })
    private fun rawKey(value: String = raw()) = MessageCredential(MessageCredentialMode.RANDOM_KEY, value.toCharArray())
    private fun password(value: String) = MessageCredential(MessageCredentialMode.PASSPHRASE, value.toCharArray())
    private fun refused(operation: () -> Unit) {
        val error = assertThrows(MessageFailure::class.java, operation)
        assertEquals("Message operation failed", error.message)
        assertNull(error.cause)
    }

    @Test fun passwordProfileAllowsShortPasswordsAndAlwaysRefreshesSaltKeyAndIv() {
        password("短").use { key ->
            val compact = JweText.seal(plain, key)
            val first = compact.split('.')
            val second = JweText.seal(plain, key).split('.')
            assertEquals(5, first.size)
            assertTrue(first.none { '=' in it })
            assertTrue(first.indices.all { first[it] != second[it] })
            val header = JSONObject(String(Base64.getUrlDecoder().decode(first[0])))
            assertEquals("PBES2-HS512+A256KW", header.getString("alg"))
            assertEquals(220_000, header.getInt("p2c"))
            assertEquals(16, Base64.getUrlDecoder().decode(header.getString("p2s")).size)
            assertEquals("A256GCM", header.getString("enc"))
            assertEquals(40, Base64.getUrlDecoder().decode(first[1]).size)
            assertEquals(MessageCredentialMode.PASSPHRASE, JweText.inspect(compact))
            assertTrue(plain.contentEquals(JweText.open(compact, key)))
            password("短 ").use { wrong -> refused { JweText.open(compact, wrong) } }
            rawKey().use { wrong -> refused { JweText.open(compact, wrong) } }
            for (i in 1..4) {
                val changed = first.toMutableList()
                changed[i] = flip(changed[i])
                refused { JweText.open(changed.joinToString("."), key) }
            }
        }
    }

    @Test fun directProfileChecksEverySegmentIncludingOriginalHeaderBytes() {
        rawKey().use { key ->
            val compact = JweText.seal(plain, key)
            val fields = compact.split('.')
            assertEquals("", fields[1])
            assertEquals(12, Base64.getUrlDecoder().decode(fields[2]).size)
            assertEquals(16, Base64.getUrlDecoder().decode(fields[4]).size)
            assertEquals(MessageCredentialMode.RANDOM_KEY, JweText.inspect(compact))
            assertTrue(plain.contentEquals(JweText.open(compact, key)))
            assertFalse(fields[2] == JweText.seal(plain, key).split('.')[2])
            val reordered = token("""{ "enc": "A256GCM", "alg": "dir" }""", fields)
            assertEquals(MessageCredentialMode.RANDOM_KEY, JweText.inspect(reordered))
            refused { JweText.open(reordered, key) }
            rawKey(raw(offset = 1)).use { wrong -> refused { JweText.open(compact, wrong) } }
            for (i in 2..4) {
                val changed = fields.toMutableList()
                changed[i] = flip(changed[i])
                refused { JweText.open(changed.joinToString("."), key) }
                changed[i] = changed[i].dropLast(1)
                refused { JweText.open(changed.joinToString("."), key) }
            }
            refused { JweText.inspect(compact.replace("..", ".AA.")) }
            refused { JweText.inspect(compact.replace("..", "=..")) }
            refused { JweText.inspect("$compact.") }
            refused { JweText.inspect(compact.dropLast(1)) }
            refused { JweText.inspect("x".repeat(8193)) }
        }
    }

    @Test fun jcaCanReadTheUtf8PasswordSaltKeyWrapAndAuthenticatedBodyIndependently() {
        val phrase = " 公开 e\u0301 🔑 "
        val parts = password(phrase).use { JweText.seal(plain, it) }.split('.')
        val decoder = Base64.getUrlDecoder()
        val header = JSONObject(String(decoder.decode(parts[0]), Charsets.UTF_8))
        val salt = "PBES2-HS512+A256KW\u0000".toByteArray() + decoder.decode(header.getString("p2s"))
        val spec = PBEKeySpec(phrase.toCharArray(), salt, header.getInt("p2c"), 256)
        val kek = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
        val contentKey = try {
            Cipher.getInstance("AESWrap").run {
                init(Cipher.UNWRAP_MODE, SecretKeySpec(kek, "AES"))
                unwrap(decoder.decode(parts[1]), "AES", Cipher.SECRET_KEY)
            }
        } finally { kek.fill(0) }
        val opened = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, contentKey, GCMParameterSpec(128, decoder.decode(parts[2])))
            updateAAD(parts[0].toByteArray(Charsets.US_ASCII))
            doFinal(decoder.decode(parts[3]) + decoder.decode(parts[4]))
        }
        try { assertTrue(plain.concatToString().toByteArray().contentEquals(opened)) }
        finally { opened.fill(0) }
    }

    @Test fun headerParsingRejectsDuplicateExtraNonLiteralOrTruncatedFieldsBeforeDerivingKeys() {
        val fields = listOf("", "", raw(12), raw(1), raw(16))
        for (bad in listOf(
            """{"alg":"dir","alg":"dir","enc":"A256GCM"}""",
            """{"alg":"dir","enc":"A256GCM","crit":["x"]}""",
            """{"alg":"dir","enc":"A256GCM","zip":"DEF"}""",
            """{"alg":"dir","enc":"A256GCM","p2c":2000}""",
            """{"alg":"dir","enc":"A128GCM"}""",
            """{"alg":"dir","enc":"A256GCM",}""",
            """{"alg":"dir","enc":"A256GCM"}{}""",
            """{"alg":"dir","enc":"A256GCM"""",
            """{"alg":"dir" /* comment */, "enc":"A256GCM"}""",
            """{'alg':'dir','enc':'A256GCM'}""",
            """{alg:"dir","enc":"A256GCM"}""",
            """{"alg":"none","enc":"A256GCM"}""",
            """{"alg":"dir"}""",
        )) refused { JweText.inspect(token(bad, fields)) }
        val pbes = listOf("", raw(40), raw(12), raw(1), raw(16))
        fun packed(count: String, salt: String = raw(16)) =
            token("""{"alg":"PBES2-HS512+A256KW","p2s":"$salt","p2c":$count,"enc":"A256GCM"}""", pbes)
        assertEquals(MessageCredentialMode.PASSPHRASE, JweText.inspect(packed("1000", raw(8))))
        assertEquals(MessageCredentialMode.PASSPHRASE, JweText.inspect(packed("300000", raw(64))))
        for (bad in listOf("0", "999", "1e5", "1000.0", "300001", "999999999999", "01000", "-2000", "\"4000\"", "1 000"))
            refused { JweText.inspect(packed(bad)) }
        for (bad in listOf(raw(7), raw(65), raw(15) + "+/", raw(16) + "=="))
            refused { JweText.inspect(packed("2048", bad)) }
        refused { JweText.inspect(packed("2048").replace(".${raw(40)}.", "..")) }
    }

    @Test fun byteBudgetsCanonicalRawKeysAndExactCredentialsAreEnforced() {
        rawKey().use { key ->
            val limit = "测".repeat(682) + "ab"
            val text = JweText.seal(limit.toCharArray(), key)
            assertTrue(limit.toCharArray().contentEquals(JweText.open(text, key)))
            for (bad in listOf("", limit + "c", "a\u0000b", "\ud800"))
                refused { JweText.seal(bad.toCharArray(), key) }
        }
        for (bad in listOf("", raw(31), raw(33), raw(64), raw() + "=", raw().dropLast(1) + "9", "!".repeat(43)))
            rawKey(bad).use { refused { JweText.seal(plain, it) } }
        for (bad in listOf("", "x".repeat(1025), "\ud800"))
            password(bad).use { refused { JweText.seal(plain, it) } }
        MessageCredential(MessageCredentialMode.KEY_FILE, charArrayOf(), ByteArray(32)).use {
            refused { JweText.seal(plain, it) }
        }
        val revoked = rawKey()
        revoked.close()
        refused { JweText.seal(plain, revoked) }
    }

    private fun token(header: String, parts: List<String>): String =
        (listOf(Base64.getUrlEncoder().withoutPadding().encodeToString(header.toByteArray())) +
            parts.drop(1)).joinToString(".")

    private fun flip(input: String) = (if (input.first() == 'A') 'B' else 'A') + input.drop(1)
}
