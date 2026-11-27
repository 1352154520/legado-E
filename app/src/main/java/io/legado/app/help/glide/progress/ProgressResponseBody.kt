package io.legado.app.help.glide.progress

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.MediaType
import okhttp3.ResponseBody
import okio.*
import java.io.IOException
import kotlin.jvm.Throws

class ProgressResponseBody internal constructor(private val url: String, private val internalProgressListener: InternalProgressListener?, private val responseBody: ResponseBody) : ResponseBody() {
    private var bufferedSource: BufferedSource? = null
    override fun contentType(): MediaType? {
        return responseBody.contentType()
    }

    override fun contentLength(): Long {
        return responseBody.contentLength()
    }

    override fun source(): BufferedSource {
        if (bufferedSource == null) {
            bufferedSource = source(responseBody.source()).buffer()
        }
        return bufferedSource!!
    }

    private fun source(source: Source): Source {
        return object : ForwardingSource(source) {
            var totalBytesRead: Long = 0
            var lastReportTime = -100L

            @Throws(IOException::class)
            override fun read(sink: Buffer, byteCount: Long): Long {
                val bytesRead = super.read(sink, byteCount)
                totalBytesRead += if (bytesRead == -1L) 0 else bytesRead
                val now = SystemClock.uptimeMillis()
                if (internalProgressListener != null && (bytesRead == -1L || now - lastReportTime >= 100)) {
                    lastReportTime = now
                    val progress = totalBytesRead
                    val complete = bytesRead == -1L
                    val length = contentLength()
                    mainThreadHandler.post { internalProgressListener.onProgress(url, progress, length, complete) }
                }
                return bytesRead
            }
        }
    }

    interface InternalProgressListener {
        fun onProgress(url: String, bytesRead: Long, totalBytes: Long, complete: Boolean)
    }

    companion object {
        private val mainThreadHandler = Handler(Looper.getMainLooper())
    }

}
