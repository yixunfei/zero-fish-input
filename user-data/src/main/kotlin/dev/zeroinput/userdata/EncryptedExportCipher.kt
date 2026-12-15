package dev.zeroinput.userdata

import dev.zeroinput.security.AesGcmKeyStore
import java.util.concurrent.CancellationException

/** Small port so export/import behavior can be tested without an Android Keystore. */
interface EncryptedExportCipher {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray
    fun hasKey(): Boolean = true
    fun deleteKey() = Unit
}

/** Consume the plaintext. Only an export still authorized after encryption owns the result. */
internal fun EncryptedExportCipher.encryptBackup(
    plaintext: ByteArray,
    associatedData: ByteArray,
    checkActive: () -> Unit,
): ByteArray {
    val encrypted = try {
        checkActive()
        encrypt(plaintext, associatedData)
    } finally {
        plaintext.fill(0)
    }
    try {
        checkActive()
        return encrypted
    } catch (failure: Throwable) {
        encrypted.fill(0)
        throw failure
    }
}

/** Recheck the picker request before decoding. Release plaintext before merging or writing. */
internal fun <T> EncryptedExportCipher.decodeBackup(
    payload: ByteArray,
    associatedData: ByteArray,
    checkActive: () -> Unit,
    invalid: () -> Nothing,
    decode: (ByteArray) -> T,
): T {
    checkActive()
    val plaintext = try {
        decrypt(payload, associatedData)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw interrupted
    } catch (_: Exception) {
        checkActive()
        invalid()
    }
    return try {
        checkActive()
        decode(plaintext)
    } finally {
        plaintext.fill(0)
    }
}

internal class KeyStoreExportCipher(alias: String) : EncryptedExportCipher {
    private val delegate = AesGcmKeyStore(alias)

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        delegate.encrypt(plaintext, associatedData)

    override fun decrypt(payload: ByteArray, associatedData: ByteArray): ByteArray =
        delegate.decrypt(payload, associatedData)

    override fun hasKey(): Boolean = delegate.hasKey()

    override fun deleteKey() = delegate.deleteKey()
}
