package dev.zeroinput.ime.settings

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.widget.SeekBar
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.ime.ui.KeyboardAppearance
import dev.zeroinput.ime.ui.KeyboardBackground
import dev.zeroinput.security.AesGcmKeyStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class KeyboardBackgroundTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun rasterImportIsBoundedAndInvalidContentFailsClosed() = fixture { f ->
        f.file.writeBytes(publicImage(2500, 1500))
        val normalized = BackgroundImageCodec.read(f.resolver, URI, CancellationSignal())
        val bitmap = BackgroundImageCodec.decode(normalized)
        try { assertTrue(bitmap.width <= 1280); assertTrue(bitmap.height <= 1280) }
        finally { bitmap.recycle(); normalized.fill(0) }
        f.file.writeBytes(ByteArray(BackgroundImageCodec.MAX_BYTES + 1))
        assertThrows(IllegalArgumentException::class.java) { BackgroundImageCodec.read(f.resolver, URI, CancellationSignal()) }
        f.file.writeText("not an image")
        assertThrows(IllegalArgumentException::class.java) { BackgroundImageCodec.read(f.resolver, URI, CancellationSignal()) }
        assertThrows(IllegalArgumentException::class.java) {
            BackgroundImageCodec.read(f.resolver, Uri.parse("file:///private/image.png"), CancellationSignal())
        }
        val cancelled = CancellationSignal().apply { cancel() }
        assertThrows(android.os.OperationCanceledException::class.java) { BackgroundImageCodec.read(f.resolver, URI, cancelled) }
    }

    @Test fun onlySuccessfulFirstImportCanReplaceAnExistingNonImageBackground() = fixture { f ->
        for (mode in KeyboardBackground.entries.filterNot { it == KeyboardBackground.IMAGE }) {
            val original = KeyboardAppearance(background = mode, backgroundOpacity = 75)
            onMain { f.settings.keyboardAppearance = original }
            f.file.writeText("invalid image")
            assertFalse(import(f))
            assertEquals(original, f.reopenSettings().keyboardAppearance)
            f.file.writeBytes(publicImage())
            assertTrue(import(f))
            val published = f.reopenSettings().keyboardAppearance
            assertTrue(published.imageRevision.isNotEmpty())
            assertEquals(original.copy(background = KeyboardBackground.IMAGE, imageRevision = published.imageRevision), published)
            assertTrue(remove(f))
        }
    }

    @Test fun successfulImageIsEncryptedReloadableAndInvalidReplacementPreservesIt() = fixture { f ->
        f.file.writeBytes(publicImage())
        assertTrue(import(f))
        val saved = f.settings.keyboardAppearance
        assertEquals(KeyboardBackground.IMAGE, saved.background)
        assertTrue(saved.imageRevision.isNotEmpty())
        val encrypted = f.imageFile(saved).readBytes()
        assertFalse(encrypted.take(4) == listOf(0x89.toByte(), 0x50.toByte(), 0x4e.toByte(), 0x47.toByte()))
        val bitmap = load(f, saved)
        assertNotNull(bitmap)
        assertEquals(Color.BLUE, bitmap?.getPixel(2, 2))
        bitmap?.recycle()
        f.file.writeText("invalid replacement")
        assertFalse(import(f))
        assertEquals(saved, f.settings.keyboardAppearance)
        val loadedAgain = load(f, saved)
        assertNotNull(loadedAgain)
        loadedAgain?.recycle()
    }

    @Test fun missingPngEndChunkCannotReplaceTheSavedImage() = fixture { f ->
        val image = publicImage()
        assertRejectedReplacement(f, image, image.copyOf(image.size - 12))
    }

    @Test fun missingJpegEndMarkerCannotReplaceTheSavedImage() = fixture { f ->
        val image = publicImage(format = Bitmap.CompressFormat.JPEG)
        assertRejectedReplacement(f, image, image.copyOf(image.size - 2))
    }

    @Suppress("DEPRECATION")
    @Test fun missingWebpTailCannotReplaceTheSavedImage() = fixture { f ->
        val image = publicImage(format = Bitmap.CompressFormat.WEBP)
        // The raster is intact, but the RIFF container promises another eight bytes.
        val incomplete = image.copyOf()
        java.nio.ByteBuffer.wrap(incomplete).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(4, image.size)
        assertRejectedReplacement(f, image, incomplete)
    }

    @Test fun prematureProviderEofCannotReplaceTheSavedImage() = fixture { f ->
        val image = publicImage()
        f.declaredLength = image.size.toLong()
        assertRejectedReplacement(f, image, image, declaredLength = image.size + 1L)
    }

    private fun assertRejectedReplacement(f: Fixture, valid: ByteArray, incomplete: ByteArray,
        declaredLength: Long = AssetFileDescriptor.UNKNOWN_LENGTH) {
        f.file.writeBytes(valid)
        assertTrue(import(f))
        val saved = f.settings.keyboardAppearance
        val ciphertext = f.imageFile(saved).readBytes()
        f.declaredLength = declaredLength
        f.file.writeBytes(incomplete)
        assertFalse(import(f))
        assertEquals(saved, f.settings.keyboardAppearance)
        assertArrayEquals(ciphertext, f.imageFile(saved).readBytes())
        checkNotNull(load(f, saved)).recycle()
    }

    @Test fun corruptedCiphertextAndMissingKeyReturnNoImage() = fixture { f ->
        f.file.writeBytes(publicImage())
        assertTrue(import(f))
        val saved = f.settings.keyboardAppearance
        val original = f.imageFile(saved).readBytes()
        f.imageFile(saved).writeBytes(original.copyOf(12))
        assertNull(load(f, saved))
        f.imageFile(saved).writeBytes(original)
        AesGcmKeyStore(f.alias).deleteKey()
        assertNull(load(f, saved))
    }

    @Test fun replacingABlockedImportReleasesTheLiveOwnerExactlyOnceBeforeIoReturns() = fixture { f ->
        f.file.writeBytes(publicImage())
        f.block = CountDownLatch(1)
        var cancellations = 0
        var completions = 0
        val released = CountDownLatch(1)
        val removed = CountDownLatch(1)
        onMain {
            f.store.import(URI, onSuperseded = { cancellations++; released.countDown() }) { completions++ }
        }
        try {
            assertTrue(f.opened.await(5, TimeUnit.SECONDS))
            onMain { f.store.remove { removed.countDown() } }
            assertTrue(released.await(5, TimeUnit.SECONDS))
        } finally { f.block?.countDown() }
        assertTrue(removed.await(10, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        assertEquals(1, cancellations)
        assertEquals(0, completions)
        assertEquals("", f.settings.keyboardAppearance.imageRevision)
    }

    @Test fun olderPanelCanEditRadiusAfterAnotherImportPublishesItsImage() = fixture { f ->
        f.file.writeBytes(publicImage())
        f.block = CountDownLatch(1)
        val released = CountDownLatch(1)
        val published = CountDownLatch(1)
        lateinit var radius: SeekBar
        onMain {
            val context = ContextThemeWrapper(instrumentation.targetContext, dev.zeroinput.ime.R.style.Theme_ZeroInput)
            val panel = AppearanceOptionsView(context, f.settings.keyboardAppearance, { edit, commit ->
                if (commit) f.settings.editKeyboardAppearance(edit) else f.settings.keyboardAppearance.edit()
            }, {}, {}, {}, AppearanceSection.KEYS)
            radius = panel.children.filterIsInstance<SeekBar>().single { it.max == 20 }
            f.store.import(URI, onSuperseded = { released.countDown() }) { fail("Replaced import completed") }
        }
        try {
            assertTrue(f.opened.await(5, TimeUnit.SECONDS))
            onMain { f.store.import(URI) { if (it) published.countDown() } }
            assertTrue(released.await(5, TimeUnit.SECONDS))
        } finally { f.block?.countDown() }
        assertTrue(published.await(10, TimeUnit.SECONDS))
        val image = f.settings.keyboardAppearance
        assertEquals(KeyboardBackground.IMAGE, image.background)
        onMain {
            val key = KeyEvent.KEYCODE_DPAD_RIGHT
            assertTrue(radius.onKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
        }
        val reopened = f.reopenSettings().keyboardAppearance
        assertEquals(image.copy(cornerRadius = image.cornerRadius + 1), reopened)
        val loaded = checkNotNull(load(f, reopened))
        try { assertEquals(Color.BLUE, loaded.getPixel(2, 2)) } finally { loaded.recycle() }
    }

    @Test fun removingWhileImportIsBlockedCannotResurrectImageOrNotifyCancelledOwner() = fixture { f ->
        f.file.writeBytes(publicImage())
        f.block = CountDownLatch(1)
        val removed = CountDownLatch(1)
        var importCallbacks = 0
        onMain { f.store.import(URI) { importCallbacks++ } }
        assertTrue(f.opened.await(5, TimeUnit.SECONDS))
        onMain { f.store.remove { assertTrue(it); removed.countDown() } }
        f.block?.countDown()
        assertTrue(removed.await(10, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        assertEquals(0, importCallbacks)
        assertEquals("", f.settings.keyboardAppearance.imageRevision)
        assertEquals(KeyboardBackground.SOLID, f.settings.keyboardAppearance.background)
        assertTrue(File(f.directory, "encrypted").listFiles().orEmpty().isEmpty())
        assertFalse(AesGcmKeyStore(f.alias).hasKey())
    }

    @Test fun failedFileRemovalStillRetiresTheKeyAndOtherCopiesAndCanBeRetried() = fixture { f ->
        f.file.writeBytes(publicImage())
        assertTrue(import(f))
        val saved = f.settings.keyboardAppearance
        val image = f.imageFile(saved)
        val blocked = File(image.path + ".new").apply { check(mkdir()) }
        val child = File(blocked, "fixture").apply { writeText("fixture") }
        val backup = File(image.path + ".bak").apply { writeBytes(image.readBytes()) }
        val unrelated = File(image.parentFile, "other.bin").apply { writeText("fixture") }
        assertFalse(remove(f))
        assertEquals("", f.settings.keyboardAppearance.imageRevision)
        assertFalse(AesGcmKeyStore(f.alias).hasKey())
        assertFalse(image.exists())
        assertFalse(backup.exists())
        assertTrue(child.isFile)
        assertNull(load(f, saved))
        assertTrue(child.delete())
        assertTrue(remove(f))
        assertFalse(blocked.exists())
        assertTrue(unrelated.isFile)
    }

    @Test fun anUnlistableStorageDirectoryIsNotReportedAsAnEmptyStore() = fixture { f ->
        val path = File(f.directory, "encrypted")
        path.writeText("fixture")
        assertFalse(remove(f))
        assertTrue(path.delete())
        assertTrue(remove(f))
    }

    @Test fun queuedPreviewsYieldToRemovalEvenWhenTheImportWorkerIsBusy() = fixture { f ->
        f.file.writeBytes(publicImage())
        assertTrue(import(f))
        val saved = f.settings.keyboardAppearance
        f.opened = CountDownLatch(1)
        f.block = CountDownLatch(1)
        val previews = CountDownLatch(4)
        val removed = CountDownLatch(1)
        var delivered = 0
        var finished = false
        onMain { f.store.import(URI) { delivered++ } }
        assertTrue(f.opened.await(5, TimeUnit.SECONDS))
        onMain {
            repeat(4) {
                f.store.load(saved) { bitmap ->
                    if (bitmap != null) { delivered++; bitmap.recycle() }
                    previews.countDown()
                }
            }
            f.store.remove { finished = it; removed.countDown() }
        }
        f.block?.countDown()
        assertTrue(removed.await(10, TimeUnit.SECONDS))
        assertTrue(finished)
        assertTrue(previews.await(5, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        assertEquals(0, delivered)
        assertFalse(f.imageFile(saved).exists())
        assertFalse(AesGcmKeyStore(f.alias).hasKey())
        assertTrue(import(f))
        checkNotNull(load(f, f.settings.keyboardAppearance)).recycle()
    }

    @Test fun detachedImageLoadDoesNotDeliverToAnOldView() = fixture { f ->
        f.file.writeBytes(publicImage())
        assertTrue(import(f))
        var callbacks = 0
        onMain { f.store.load(f.settings.keyboardAppearance) { callbacks++; it?.recycle() }.close() }
        val barrier = CountDownLatch(1)
        onMain { f.store.remove { barrier.countDown() }.close() }
        // Removal is durable even after its UI owner closes.
        val drain = load(f, KeyboardAppearance())
        assertNull(drain)
        instrumentation.waitForIdleSync()
        assertEquals(0, callbacks)
        assertTrue(File(f.directory, "encrypted").listFiles().orEmpty().isEmpty())
    }

    private fun remove(f: Fixture): Boolean {
        var result = false
        val done = CountDownLatch(1)
        onMain { f.store.remove { result = it; done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return result
    }

    private fun import(f: Fixture): Boolean {
        var result = false
        val done = CountDownLatch(1)
        onMain { f.store.import(URI) { result = it; done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return result
    }

    private fun load(f: Fixture, value: KeyboardAppearance): Bitmap? {
        var result: Bitmap? = null
        val done = CountDownLatch(1)
        onMain { f.store.load(value) { result = it; done.countDown() } }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        return result
    }

    private fun fixture(test: (Fixture) -> Unit) {
        val f = Fixture(instrumentation.targetContext)
        try { test(f) } finally {
            f.block?.countDown()
            val done = CountDownLatch(1)
            onMain { f.store.remove { done.countDown() } }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            onMain { f.store.close() }
            f.file.delete()
            f.directory.deleteRecursively()
        }
    }

    private fun publicImage(width: Int = 80, height: Int = 40,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        return try { ByteArrayOutputStream().use { check(bitmap.compress(format, 100, it)); it.toByteArray() } }
        finally { bitmap.recycle() }
    }

    private fun onMain(action: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        checkNotNull(result).getOrThrow()
    }

    private class Fixture(base: Context) {
        private val id = UUID.randomUUID().toString()
        val directory = File(base.noBackupFilesDir, "appearance-test-$id").apply { mkdirs() }
        val alias = "zeroinput.appearance-test.$id"
        val file = File.createTempFile("public-background", ".png", base.cacheDir)
        @Volatile var opened = CountDownLatch(1)
        @Volatile var block: CountDownLatch? = null
        @Volatile var declaredLength = AssetFileDescriptor.UNKNOWN_LENGTH
        private val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences("$name-$id", mode)
        }
        val settings = SettingsRepository(context)
        fun reopenSettings() = SettingsRepository(context)
        val resolver = ContentResolver.wrap(object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
            override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
                opened.countDown()
                check(block?.await(10, TimeUnit.SECONDS) != false)
                return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
                    0, declaredLength)
            }
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
        })
        val store = KeyboardBackgroundStore(context, settings, resolver, alias)
        fun imageFile(value: KeyboardAppearance) = File(directory, "encrypted/keyboard-background-${value.imageRevision}.bin")
    }

    companion object { private val URI = Uri.parse("content://fixture/background") }
}
