package io.legado.app.utils

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/** Read a bounded window without available(), truncated skips, or 32-bit file offsets. */
object ByteRangeReader {
    fun read(channel: SeekableByteChannel, offset: Long, limit: Int): ByteArray {
        require(offset >= 0 && limit >= 0)
        val length = minOf(limit.toLong(), (channel.size() - offset).coerceAtLeast(0)).toInt()
        if (length == 0) return ByteArray(0)
        channel.position(offset)
        val buffer = ByteBuffer.allocate(length)
        while (buffer.hasRemaining()) {
            val count = channel.read(buffer)
            if (count < 0) break
            if (count == 0) throw IOException("Local file read made no progress")
        }
        return buffer.array().let { if (buffer.position() == length) it else it.copyOf(buffer.position()) }
    }

    fun read(input: InputStream, offset: Long, limit: Int): ByteArray {
        require(offset >= 0 && limit >= 0)
        var remaining = offset
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped
            else if (input.read() < 0) return ByteArray(0)
            else remaining--
        }
        val buffer = ByteArray(limit)
        var count = 0
        while (count < limit) {
            val read = input.read(buffer, count, limit - count)
            if (read < 0) break
            if (read == 0) {
                val byte = input.read()
                if (byte < 0) break
                buffer[count++] = byte.toByte()
            } else count += read
        }
        return if (count == limit) buffer else buffer.copyOf(count)
    }
}
