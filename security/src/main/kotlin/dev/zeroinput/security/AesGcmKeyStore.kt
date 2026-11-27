package dev.zeroinput.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class AesGcmKeyStore(
    private val alias: String,
) {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray, allowKeyCreation: Boolean = true): ByteArray =
        AesGcmEnvelope.encrypt(plaintext, associatedData, if (allowKeyCreation) getOrCreateKey() else existingKey())

    fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
        AesGcmEnvelope.decrypt(envelope, associatedData, ::existingKey)

    private fun existingKey(): SecretKey = loadKeyStore().getKey(alias, null) as? SecretKey
        ?: throw UnrecoverableKeyException("Encryption key is unavailable")

    fun deleteKey() = synchronized(keyMutationLock) {
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    /** Provider failures must remain distinguishable from an absent key during data deletion. */
    fun hasKey(): Boolean = loadKeyStore().containsAlias(alias)

    private fun getOrCreateKey(): SecretKey = synchronized(keyMutationLock) {
        val keyStore = loadKeyStore()
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return@synchronized it }
        if (keyStore.containsAlias(alias)) throw UnrecoverableKeyException("Encryption key is unavailable")

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        val specification = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(specification)
        generator.generateKey()
    }

    private fun loadKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply {
        load(null)
    }

    private companion object {
        val keyMutationLock = Any()
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_SIZE_BITS = 256
    }
}
