package dev.zeroinput.ime.textstego

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import dev.zeroinput.ime.ZeroInputApplication
import dev.zeroinput.ime.clipboardguard.ClipboardDeviceTestSupport as Device
import dev.zeroinput.ime.ui.CipherFormat
import dev.zeroinput.security.message.MessageCredential
import dev.zeroinput.security.message.MessageCredentialMode
import dev.zeroinput.security.message.MessageKdf
import dev.zeroinput.security.message.MessageKeyFile
import dev.zeroinput.security.message.MessageCipher
import dev.zeroinput.security.message.MessageStage
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 30)
class StegoKeyFilePlatformTest {
    @Test fun generatedStandaloneFileCanBeReopenedAsAKeyFactorAndCannotBeOverwritten() {
        val file = File.createTempFile("message-public-export-", ".zikey", Device.context.cacheDir)
        try {
            val resolver = ContentResolver.wrap(PublicProvider(file))
            assertEquals(StegoKeyFileWriteResult.NOT_WRITTEN, StegoKeyFileWrite().write(resolver, URI) { false })
            assertEquals(0, file.length())
            assertEquals(StegoKeyFileWriteResult.WRITTEN, StegoKeyFileWrite().write(resolver, URI) { true })
            assertEquals(32, file.length())
            val factor = requireNotNull(StegoKeyFileRead().read(resolver, URI) { true })
            try {
                assertEquals(StegoKeyFileWriteResult.NOT_WRITTEN, StegoKeyFileWrite().write(resolver, URI) { true })
                assertArrayEquals(factor, StegoKeyFileRead().read(resolver, URI) { true })
                val sample = "办公记录\r\n只用于公开回归。".toCharArray()
                val stages = listOf(MessageStage(MessageCipher.CAMELLIA, 192), MessageStage(MessageCipher.XCHACHA20))
                val profile = StegoWordingProfile.PROSE_WINDOW
                MessageCredential(MessageCredentialMode.KEY_FILE, charArrayOf(), factor).use { key ->
                    val carrier = StegoWordingCodec.seal(Device.context.assets, profile, sample, key, stages, MessageKdf.NONE, false) { true }
                    val opened = StegoWordingCodec.open(Device.context.assets, profile, carrier.text, key, { true }) {
                        it.mode == MessageCredentialMode.KEY_FILE && it.kdf == MessageKdf.NONE
                    }
                    assertArrayEquals(sample, opened)
                }
            } finally { factor.fill(0) }
        } finally { assertTrue(file.delete()) }
    }

    @Test fun losingContextAfterDispatchReportsAnUncertainWrite() {
        val file = File.createTempFile("message-public-export-", ".zikey", Device.context.cacheDir)
        try {
            val operation = StegoKeyFileWrite()
            val result = operation.write(ContentResolver.wrap(PublicProvider(file)), URI) { !operation.hasDispatched }
            assertEquals(StegoKeyFileWriteResult.UNCERTAIN, result)
            assertEquals(32L, file.length())
        } finally { assertTrue(file.delete()) }
    }

    @Test fun leavingAfterWriteBeforeDeliveryRetainsJustOneWarningAndNeverRepeatsTheWrite() {
        val file = File.createTempFile("message-public-export-", ".zikey", Device.context.cacheDir)
        val handoff = (Device.context.applicationContext as ZeroInputApplication).graph.stegoHandoff
        try {
            val provider = PublicProvider(file)
            val operation = StegoKeyFileWrite()
            assertEquals(StegoKeyFileWriteResult.WRITTEN, operation.write(ContentResolver.wrap(provider), URI) { true })
            Device.onMain {
                handoff.abandonKeyExport(operation)
                assertTrue(handoff.takeKeyExportWarning())
                assertFalse(handoff.takeKeyExportWarning())
                handoff.abandonKeyExport(StegoKeyFileWrite())
                assertFalse(handoff.takeKeyExportWarning())
            }
            assertEquals(1, provider.opens)
            assertEquals(32L, file.length())
        } finally { assertTrue(file.delete()) }
    }

    @Test fun cancellingDoesNotWaitForAProviderStuckInItsCancelCallback() {
        for (export in listOf(false, true)) {
            val file = File.createTempFile("message-public-cancel-", ".bin", Device.context.cacheDir)
            val executor = Executors.newFixedThreadPool(2)
            val release = CountDownLatch(1)
            val provider = PublicProvider(file).apply { block = true; cancelWait = release }
            val read = StegoKeyFileRead()
            val write = StegoKeyFileWrite()
            try {
                val resolver = ContentResolver.wrap(provider)
                val operation = executor.submit<Boolean> {
                    if (export) write.write(resolver, URI) { true } == StegoKeyFileWriteResult.NOT_WRITTEN
                    else read.read(resolver, URI) { true } == null
                }
                assertTrue(provider.entered.await(2, TimeUnit.SECONDS))
                val close = executor.submit { if (export) write.close() else read.close() }
                assertTrue(provider.cancelled.await(2, TimeUnit.SECONDS))
                close.get(1, TimeUnit.SECONDS)
                release.countDown()
                assertTrue(operation.get(2, TimeUnit.SECONDS))
                assertFalse(write.hasDispatched)
            } finally {
                release.countDown()
                provider.cancelled.countDown()
                executor.shutdownNow()
                assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
                assertTrue(file.delete())
            }
        }
    }

    @Test fun rejectedCancellationStillRevokesAnOpenAndTheIoWorkerClosesTheLateDescriptor() {
        val file = File.createTempFile("message-public-rejected-", ".bin", Device.context.cacheDir)
        val provider = PublicProvider(file).apply { block = true }
        val executor = Executors.newSingleThreadExecutor()
        val write = StegoKeyFileWrite(StegoFileHandle { throw RejectedExecutionException() })
        try {
            val task = executor.submit<StegoKeyFileWriteResult> { write.write(ContentResolver.wrap(provider), URI) { true } }
            assertTrue(provider.entered.await(2, TimeUnit.SECONDS))
            write.close()
            provider.cancelled.countDown()
            assertEquals(StegoKeyFileWriteResult.NOT_WRITTEN, task.get(2, TimeUnit.SECONDS))
            assertFalse(write.hasDispatched)
            assertFalse(requireNotNull(provider.returnedDescriptor).valid())
            assertEquals(0L, file.length())
        } finally {
            provider.cancelled.countDown()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
            assertTrue(file.delete())
        }
    }

    @Test fun aSlowProviderCanCompleteAfterFiveSecondsWithoutPersistingAccess() {
        val bytes = ByteArray(128) { it.toByte() }
        val file = File.createTempFile("message-public-slow-", ".bin", Device.context.cacheDir)
        try {
            file.writeBytes(bytes)
            val provider = PublicProvider(file).apply { delayMillis = 5500 }
            val end = android.os.SystemClock.elapsedRealtime() + 120_000
            assertArrayEquals(MessageKeyFile.factor(ByteArrayInputStream(bytes)),
                StegoKeyFileRead().read(ContentResolver.wrap(provider), URI) { android.os.SystemClock.elapsedRealtime() < end })
        } finally { assertTrue(file.delete()) }
    }

    @Test fun temporaryProviderReadChecksActualBoundsAndNeverPersistsAUriGrant() {
        val bytes = ByteArray(128) { it.toByte() }
        val publicFile = File.createTempFile("message-public-", ".bin", Device.context.cacheDir)
        val grants = Device.context.contentResolver.persistedUriPermissions.map { it.uri }
        try {
            val provider = PublicProvider(publicFile)
            val resolver = ContentResolver.wrap(provider)
            val enhanced = CipherFileUse(CipherFormat.ENHANCED, MessageCredentialMode.KEY_FILE, decrypt = false)
            val xianyu = enhanced.copy(format = CipherFormat.XIANYU)
            publicFile.writeBytes(bytes)
            assertArrayEquals(MessageKeyFile.factor(ByteArrayInputStream(bytes)), StegoKeyFileRead().read(resolver, URI) { true })
            assertArrayEquals(MessageKeyFile.factor(bytes.inputStream()), StegoKeyFileRead(enhanced).read(resolver, URI) { true })
            assertArrayEquals(java.security.MessageDigest.getInstance("SHA-256").digest(bytes),
                StegoKeyFileRead(xianyu).read(resolver, URI) { true })
            for (size in listOf(0, 31, 1_048_577)) {
                publicFile.writeBytes(ByteArray(size))
                assertNull(StegoKeyFileRead().read(resolver, URI) { true })
                assertNull(StegoKeyFileRead(xianyu).read(resolver, URI) { true })
            }
            val opens = provider.opens
            assertNull(StegoKeyFileRead(xianyu.copy(format = CipherFormat.JWE)).read(resolver, URI) { true })
            assertNull(StegoKeyFileRead(enhanced).read(resolver, URI) { false })
            assertNull(StegoKeyFileRead().read(resolver, Uri.parse("file:///public-fixture")) { true })
            assertNull(StegoKeyFileRead().apply { close() }.read(resolver, URI) { true })
            assertEquals(opens, provider.opens)
            assertEquals(grants, Device.context.contentResolver.persistedUriPermissions.map { it.uri })
        } finally { assertTrue(publicFile.delete()) }
    }

    @Test fun cancellingProviderOpenRejectsItsLateResultAndReleasesWorker() {
        val publicFile = File.createTempFile("message-public-", ".bin", Device.context.cacheDir)
        val executor = Executors.newSingleThreadExecutor()
        val provider = PublicProvider(publicFile).apply { block = true }
        val read = StegoKeyFileRead()
        try {
            val task = executor.submit<ByteArray?> { read.read(ContentResolver.wrap(provider), URI) { true } }
            assertTrue(provider.entered.await(2, TimeUnit.SECONDS))
            read.close()
            assertTrue(provider.cancelled.await(2, TimeUnit.SECONDS))
            assertNull(task.get(2, TimeUnit.SECONDS))
            assertEquals(1, executor.submit<Int> { 1 }.get(2, TimeUnit.SECONDS))
        } finally {
            read.close(); provider.cancelled.countDown(); executor.shutdownNow()
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS)); assertTrue(publicFile.delete())
        }
    }

    private class PublicProvider(private val file: File) : ContentProvider() {
        var opens = 0
        var block = false
        var cancelWait: CountDownLatch? = null
        var returnedDescriptor: java.io.FileDescriptor? = null
        var delayMillis = 0L
        val entered = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
            opens++
            if (delayMillis > 0) android.os.SystemClock.sleep(delayMillis)
            if (block) {
                signal?.setOnCancelListener {
                    cancelled.countDown()
                    cancelWait?.await(5, TimeUnit.SECONDS)
                }
                entered.countDown()
                check(cancelled.await(5, TimeUnit.SECONDS))
                signal?.throwIfCanceled()
            }
            return ParcelFileDescriptor.open(file, if (mode == "rw") ParcelFileDescriptor.MODE_READ_WRITE
                else ParcelFileDescriptor.MODE_READ_ONLY).also { returnedDescriptor = it.fileDescriptor }
        }
        override fun openFile(uri: Uri, mode: String) = openFile(uri, mode, null)
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    }
    companion object { private val URI = Uri.parse("content://dev.zeroinput.public-fixture/message-key") }
}
