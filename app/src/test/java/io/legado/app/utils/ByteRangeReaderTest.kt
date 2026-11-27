package io.legado.app.utils

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

class ByteRangeReaderTest {
    @Test fun seeksBeyondTwoGigabytesWithoutReadingThePrefix() {
        val offset = Int.MAX_VALUE.toLong() + 8192
        val tail = "章节正文".toByteArray()
        val channel = object : SeekableByteChannel {
            var pos = 0L
            override fun position() = pos
            override fun position(newPosition: Long): SeekableByteChannel { pos = newPosition; return this }
            override fun size() = offset + tail.size
            override fun isOpen() = true
            override fun close() = Unit
            override fun truncate(size: Long): SeekableByteChannel = error("unexpected truncate")
            override fun write(src: ByteBuffer) = error("unexpected write")
            override fun read(dst: ByteBuffer): Int {
                assertTrue("must seek directly to the tail", pos >= offset)
                val index = (pos - offset).toInt()
                val count = minOf(2, tail.size - index, dst.remaining())
                if (count == 0) return -1
                dst.put(tail, index, count); pos += count
                return count
            }
        }
        val actual = ByteRangeReader.read(channel, offset, 1024)
        assertEquals("章节正文", actual.toString(Charsets.UTF_8))
    }

    @Test fun streamFallbackHandlesShortReadsZeroAvailableAndIncompleteSkips() {
        val bytes = "0123456789abcdef".toByteArray()
        val input = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun available() = 0
            override fun skip(n: Long) = 0L
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(2, len))
        }
        input.use { assertArrayEquals("6789abc".toByteArray(), ByteRangeReader.read(it, 6, 7)) }
    }

    @Test fun streamFallbackReturnsOnlyRealBytesAtEof() {
        assertArrayEquals("89".toByteArray(), ByteRangeReader.read(ByteArrayInputStream("0123456789".toByteArray()), 8, 20))
        assertEquals(0, ByteRangeReader.read(ByteArrayInputStream(byteArrayOf(1)), 50, 20).size)
    }
}
