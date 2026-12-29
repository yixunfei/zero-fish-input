package dev.zeroinput.ime.settings

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedInputTest {
    @Test fun anAlreadyRevokedReadReleasesTheSuppliedStreamWithoutReadingIt() {
        var closes = 0
        val input = object : ByteArrayInputStream(byteArrayOf(42)) {
            override fun close() { closes++ }
        }
        assertThrows(IllegalStateException::class.java) { input.readBoundedBytesAndClose(1) { false } }
        assertEquals(1, input.available())
        assertEquals(1, closes)
    }

    @Test
    fun readsInputAtLimit() {
        val input = byteArrayOf(1, 2, 3, 4)

        val result = ByteArrayInputStream(input).readBoundedBytesAndClose(input.size)

        assertArrayEquals(input, result)
    }

    @Test
    fun rejectsInputAboveLimit() {
        val input = ByteArrayInputStream(ByteArray(32))
        assertThrows(BoundedInputTooLargeException::class.java) {
            input.readBoundedBytesAndClose(3)
        }
        assertEquals(28, input.available())
    }

    @Test fun revocationBetweenChunksStopsBeforeAnotherReadAndWipesTheBuffer() {
        var reads = 0
        lateinit var scratch: ByteArray
        val input = object : ByteArrayInputStream(byteArrayOf(1, 2, 3)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                reads++
                scratch = buffer
                return super.read(buffer, offset, 1)
            }
        }
        assertThrows(IllegalStateException::class.java) { input.readBoundedBytesAndClose(3) { reads == 0 } }
        assertEquals(1, reads)
        assertTrue(scratch.all { it == 0.toByte() })
    }

    @Test fun aProviderThatMakesNoProgressIsRejectedOnTheFirstRead() {
        var reads = 0
        val input = object : ByteArrayInputStream(byteArrayOf(1)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int) = if (++reads == 1) 0 else -1
        }
        assertThrows(IllegalArgumentException::class.java) { input.readBoundedBytesAndClose(3) }
        assertEquals(1, reads)
    }

    @Test fun cancellationDuringClosePreventsHandoff() {
        var closes = 0
        val input = object : ByteArrayInputStream(byteArrayOf(1)) {
            override fun close() { closes++ }
        }
        assertThrows(IllegalStateException::class.java) { input.readBoundedBytesAndClose(1) { closes == 0 } }
        assertEquals(1, closes)
    }

    @Test fun closeFailurePropagatesAndWipesTheReadBuffer() {
        lateinit var scratch: ByteArray
        val input = object : ByteArrayInputStream(byteArrayOf(42)) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                scratch = buffer
                return super.read(buffer, offset, length)
            }
            override fun close() { throw IOException() }
        }
        assertThrows(IOException::class.java) { input.readBoundedBytesAndClose(1) }
        assertTrue(scratch.all { it == 0.toByte() })
    }
}
