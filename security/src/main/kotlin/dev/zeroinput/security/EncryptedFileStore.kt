package dev.zeroinput.security

import android.content.Context
import androidx.core.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

class EncryptedFileStore(
    context: Context,
    fileName: String,
    keyAlias: String,
) : EncryptedStore {
    private val file = File(context.noBackupFilesDir, "encrypted/$fileName")
    private val atomicFile = AtomicFile(file)
    private val cipher = AesGcmKeyStore(keyAlias)
    private val associatedData = "zeroinput:$fileName:v1".toByteArray(StandardCharsets.UTF_8)
    private val lock = Any()

    fun hasCommittedData(): Boolean = synchronized(lock) {
        file.exists() || File(file.path + ".bak").exists()
    }

    override fun read(): ByteArray? = synchronized(lock) {
        try {
            atomicFile.openRead().use { fileInput ->
                val size = fileInput.channel.size()
                if (size !in 1L..MAX_ENVELOPE_BYTES.toLong()) throw IOException("Invalid encrypted data size")
                val encrypted = ByteArray(size.toInt())
                try {
                    val input = DataInputStream(fileInput)
                    input.readFully(encrypted)
                    if (input.read() != -1) throw IOException("Encrypted data size changed during read")
                    cipher.decrypt(encrypted, associatedData)
                } finally {
                    encrypted.fill(0)
                }
            }
        } catch (_: FileNotFoundException) {
            if (file.exists() || File(file.path + ".bak").exists()) {
                throw IOException("Encrypted data could not be read")
            }
            null
        } catch (_: GeneralSecurityException) {
            throw IOException("Encrypted data could not be authenticated or decrypted")
        } catch (error: IllegalArgumentException) {
            throw IOException("Encrypted data has an invalid format", error)
        }
    }

    override fun write(plaintext: ByteArray) = writeIfActive(plaintext) {}

    override fun writeGuarded(plaintext: ByteArray, beforeCommit: () -> Unit) =
        writeIfActive(plaintext, beforeCommit = beforeCommit)

    /** Consumes [plaintext] on every exit. [beforeCommit] revalidates authorization immediately before publication. */
    fun writeIfActive(plaintext: ByteArray, allowKeyCreation: Boolean = true, beforeCommit: () -> Unit) = synchronized(lock) {
        var encrypted: ByteArray? = null
        var output: java.io.FileOutputStream? = null
        try {
            if (plaintext.size > MAX_PLAINTEXT_BYTES) throw IOException("Encrypted data exceeds the size limit")
            file.parentFile?.mkdirs()
            encrypted = cipher.encrypt(plaintext, associatedData, allowKeyCreation)
            output = atomicFile.startWrite()
            output.write(encrypted)
            beforeCommit()
            atomicFile.finishWrite(output)
            output = null
            // AtomicFile logs rename failures without throwing; callers must not publish an unsaved update.
            if (!file.isFile || File(file.path + ".new").exists() || File(file.path + ".bak").exists()) {
                throw IOException("Encrypted data could not be committed")
            }
        } catch (error: Throwable) {
            output?.let { atomicFile.failWrite(it) }
            throw error
        } finally {
            plaintext.fill(0)
            encrypted?.fill(0)
        }
    }

    override fun delete(deleteKey: Boolean) = synchronized(lock) {
        try { atomicFile.delete() } finally { if (deleteKey) cipher.deleteKey() }
        if (listOf(file, File(file.path + ".bak"), File(file.path + ".new")).any(File::exists)) {
            throw IOException("Encrypted data deletion is incomplete")
        }
    }

    private companion object {
        // The largest current payload is the keyboard background image.
        const val MAX_PLAINTEXT_BYTES = 12 * 1024 * 1024
        const val MAX_ENVELOPE_BYTES = MAX_PLAINTEXT_BYTES + AesGcmEnvelope.MAX_OVERHEAD
    }
}
