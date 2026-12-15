package dev.zeroinput.ime.testing

import dev.zeroinput.ime.expressions.ExpressionManagerActivity
import dev.zeroinput.security.AesGcmKeyStore
import dev.zeroinput.security.EncryptedStore
import dev.zeroinput.userdata.EncryptedExportCipher
import dev.zeroinput.userdata.PersonalExpressionRepository

/** Nonexported UI fixture. It never opens production expression storage. */
class ExpressionManagerFixtureActivity : ExpressionManagerActivity() {
    override val repository: PersonalExpressionRepository get() = fixtureRepository

    companion object {
        val fixtureRepository = PersonalExpressionRepository(object : EncryptedStore {
            private var bytes: ByteArray? = null
            override fun read() = bytes?.copyOf()
            override fun write(plaintext: ByteArray) {
                bytes?.fill(0)
                bytes = plaintext.copyOf()
                plaintext.fill(0)
            }
            override fun delete(deleteKey: Boolean) { bytes?.fill(0); bytes = null }
        }, FixtureExpressionCipher())
    }
}

/** Clearing a fixture must never delete the user's expression export key. */
internal class FixtureExpressionCipher : EncryptedExportCipher {
    private val key = AesGcmKeyStore("dev.zeroinput.test.expression.export.${java.util.UUID.randomUUID()}")
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray) = key.encrypt(plaintext, associatedData)
    override fun decrypt(payload: ByteArray, associatedData: ByteArray) = key.decrypt(payload, associatedData)
    override fun hasKey() = key.hasKey()
    override fun deleteKey() = key.deleteKey()
}
