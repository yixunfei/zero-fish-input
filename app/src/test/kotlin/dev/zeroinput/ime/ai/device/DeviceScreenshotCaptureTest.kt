package dev.zeroinput.ime.ai.device

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class DeviceScreenshotCaptureTest {
    private val bounds = Rect(0, 0, 8, 6)
    private val masks = listOf(Rect(2, 2, 5, 5))

    @Test fun missingMutableCopyNeverFallsBackToOriginalFrame() = failedConversion { null }

    @Test fun bitmapConversionExceptionCompletesWithoutAFrame() = failedConversion {
        throw IllegalArgumentException("Unsupported conversion")
    }

    @Test fun bitmapAllocationFailureCompletesWithoutAFrame() = failedConversion {
        throw OutOfMemoryError()
    }

    private fun failedConversion(copy: (Bitmap) -> Bitmap?) {
        val original = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        var attempts = 0
        var releases = 0
        val capture = DeviceScreenshotCapture({ true }) { source ->
            attempts++
            copy(source)
        }
        capture.success(bounds, masks, { original }, { releases++ })
        assertEquals(1, attempts)
        assertTrue(original.isRecycled)
        assertEquals(1, releases)
        assertTrue(capture.finished)
        assertNull(capture.await())
    }

    @Test fun lateSuccessAfterFailureOnlyClosesTheBuffer() {
        val capture = DeviceScreenshotCapture({ true })
        var releases = 0
        capture.fail()
        capture.success(bounds, masks, { throw AssertionError("Expired frame read") }, { releases++ })
        assertEquals(1, releases)
        assertNull(capture.await())
    }

    @Test fun invalidationBeforeDeliveryDiscardsTheFinishedFrame() {
        var current = true
        val capture = DeviceScreenshotCapture({ current })
        val original = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        capture.success(bounds, masks, { original }, {})
        current = false
        assertTrue(original.isRecycled)
        assertNull(capture.await())
    }

    @Test fun unredactedFrameNeedsNoMutableCopyAndCanOnlyBeTakenOnce() {
        val original = Bitmap.createBitmap(8, 6, Bitmap.Config.ARGB_8888)
        var releases = 0
        val capture = DeviceScreenshotCapture({ true }) { throw AssertionError("Unexpected copy") }
        capture.success(bounds, emptyList(), { original }, { releases++ })
        assertTrue(original.isRecycled)
        assertEquals(1, releases)
        val frame = requireNotNull(capture.await())
        try { assertTrue(frame.isNotEmpty()) } finally { frame.fill(0) }
        assertNull(capture.await())
    }
}
