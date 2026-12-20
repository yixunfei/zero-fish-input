package dev.zeroinput.ime

import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.security.AesGcmKeyStore
import dev.zeroinput.security.EncryptedFileStore
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedFileStoreTest {
    @Test fun cancellationAfterStagingPreservesTheOriginalEncryptedFile() {
        val alias = "public-test-${UUID.randomUUID()}"
        val store = EncryptedFileStore(InstrumentationRegistry.getInstrumentation().targetContext, "$alias.bin", alias)
        try {
            store.write(byteArrayOf(1))
            val next = byteArrayOf(2)
            assertThrows(java.util.concurrent.CancellationException::class.java) {
                store.writeGuarded(next) { throw java.util.concurrent.CancellationException() }
            }
            assertTrue(next.all { it == 0.toByte() })
            assertTrue(byteArrayOf(1).contentEquals(store.read()))
        } finally { store.delete(deleteKey = true) }
    }

    @Test fun malformedEnvelopeIsReportedAsIoFailureWithoutProducingPlaintext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "public-test-${UUID.randomUUID()}"
        val name = "$alias.bin"
        val file = File(context.noBackupFilesDir, "encrypted/$name")
        val store = EncryptedFileStore(context, name, alias)
        try {
            file.parentFile?.mkdirs()
            file.writeBytes(byteArrayOf(0, 0, 0, 1))
            val error = assertThrows(IOException::class.java) { store.read() }
            assertEquals("Encrypted data has an invalid format", error.message)
            assertTrue(store.hasCommittedData())
        } finally { store.delete(deleteKey = true) }
        assertEquals(null, store.read())
    }

    @Test fun oversizedCommittedFileFailsBeforeKeystoreAccessAndCanBePurged() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "public-test-${UUID.randomUUID()}"
        val name = "$alias.bin"
        val file = File(context.noBackupFilesDir, "encrypted/$name")
        val store = EncryptedFileStore(context, name, alias)
        try {
            file.parentFile?.mkdirs()
            RandomAccessFile(file, "rw").use { it.setLength(13L * 1024 * 1024) }
            assertEquals("Invalid encrypted data size", assertThrows(IOException::class.java) { store.read() }.message)
            assertTrue(store.hasCommittedData())
        } finally { store.delete(deleteKey = true) }
        assertEquals(null, store.read())
    }

    @Test fun concurrentFirstWritesShareOneKeyAndUnreadableCiphertextIsReportedAsIoFailure() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "public-test-${UUID.randomUUID()}"
        val names = List(4) { "$alias-$it.bin" }
        val stores = names.map { EncryptedFileStore(context, it, alias) }
        val workers = Executors.newFixedThreadPool(stores.size)
        val ready = CountDownLatch(stores.size)
        val start = CountDownLatch(1)
        try {
            val writes = stores.mapIndexed { index, store ->
                workers.submit {
                    ready.countDown()
                    check(start.await(10, TimeUnit.SECONDS))
                    store.write("fixture-$index".toByteArray())
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            writes.forEach { it.get(15, TimeUnit.SECONDS) }
            stores.forEachIndexed { index, store -> assertEquals("fixture-$index", store.read()?.decodeToString()) }

            val file = File(context.noBackupFilesDir, "encrypted/${names.first()}")
            val bytes = file.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertThrows(IOException::class.java) { stores.first().read() }

            AesGcmKeyStore(alias).deleteKey()
            assertThrows(IOException::class.java) { stores.last().read() }
        } finally {
            start.countDown()
            workers.shutdownNow()
            workers.awaitTermination(15, TimeUnit.SECONDS)
            stores.forEach { it.delete(deleteKey = false) }
            AesGcmKeyStore(alias).deleteKey()
        }
    }
}
