package io.legado.app.help.glide

import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.HttpException
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.util.ContentLengthInputStream
import com.script.rhino.runScriptWithContext
import io.legado.app.data.entities.BaseSource
import io.legado.app.exception.NoStackTraceException
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.http.addHeaders
import io.legado.app.help.http.okHttpClient
import io.legado.app.help.http.okHttpClientManga
import io.legado.app.help.source.SourceHelp
import io.legado.app.model.ReadManga
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.ImageUtils
import io.legado.app.utils.isWifiConnect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import splitties.init.appCtx
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream


class OkHttpStreamFetcher(
    private val url: GlideUrl,
    private val options: Options,
) :
    DataFetcher<InputStream>, okhttp3.Callback {
    private var stream: InputStream? = null
    private var responseBody: ResponseBody? = null
    private var callback: DataFetcher.DataCallback<in InputStream>? = null
    private var source: BaseSource? = null
    private val manga = options.get(OkHttpModelLoader.mangaOption) == true
    private val mangaBook = if (manga) {
        ReadManga.book?.takeIf { it.origin == options.get(OkHttpModelLoader.sourceOriginOption) }
    } else null
    private val coroutineContext = SupervisorJob()
    private val coroutineScope = CoroutineScope(coroutineContext)
    private lateinit var analyzedUrl: GlideUrl
    @Volatile private var cancelled = false

    @Volatile
    private var call: Call? = null

    companion object {
        private val failUrl = hashSetOf<String>()
        private val mangaLoads = MangaLoadLimiter()
    }

    override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
        if (manga) {
            coroutineScope.launch(IO) {
                mangaLoads.withLoad(background = priority == Priority.LOW) {
                    if (cancelled) return@withLoad
                    startLoad(callback)
                    // Retain the slot through decryption and Glide's stream decoding.
                    awaitCancellation()
                }
            }
        } else {
            startLoad(callback)
        }
    }

    private fun startLoad(callback: DataFetcher.DataCallback<in InputStream>) {
        if (failUrl.contains(url.toStringUrl())) {
            callback.onLoadFailed(NoStackTraceException("跳过加载失败的图片"))
            return
        }
        val loadOnlyWifi = options.get(OkHttpModelLoader.loadOnlyWifiOption) ?: false
        if (loadOnlyWifi && !appCtx.isWifiConnect) {
            callback.onLoadFailed(NoStackTraceException("只在wifi加载图片"))
            return
        }

        try {
            options.get(OkHttpModelLoader.sourceOriginOption)?.let { sourceUrl ->
                source = SourceHelp.getSource(sourceUrl)
            }

            analyzedUrl = AnalyzeUrl(
                url.toString(),
                source = source,
                ruleData = mangaBook,
                coroutineContext = coroutineContext
            ).getGlideUrl()

            val requestBuilder = Request.Builder().url(analyzedUrl.toStringUrl())
            requestBuilder.addHeaders(analyzedUrl.headers)
            val request: Request = requestBuilder.build()
            this.callback = callback
            call = if (manga) {
                okHttpClientManga.newCall(request)
            } else {
                okHttpClient.newCall(request)
            }
            call?.let { if (cancelled) it.cancel() else it.enqueue(this) }
        } catch (e: Exception) {
            callback.onLoadFailed(e)
        }
    }

    override fun cleanup() {
        cancelled = true
        callback = null
        coroutineContext.cancel()
        kotlin.runCatching {
            stream?.close()
        }
        runCatching { responseBody?.close() }
    }

    override fun cancel() {
        cancelled = true
        call?.cancel()
        coroutineContext.cancel()
    }

    override fun getDataClass(): Class<InputStream> {
        return InputStream::class.java
    }

    override fun getDataSource(): DataSource {
        return DataSource.REMOTE
    }

    override fun onFailure(call: Call, e: IOException) {
        callback?.onLoadFailed(e)
    }

    override fun onResponse(call: Call, response: Response) {
        if (cancelled) {
            response.close()
            return
        }
        responseBody = response.body
        if (!response.isSuccessful) {
            if (!manga) {
                failUrl.add(url.toStringUrl())
            }
            callback?.onLoadFailed(HttpException(response.message, response.code))
            return
        }
        if (ImageUtils.skipDecode(source, !manga)) {
            onStreamReady(responseBody!!.byteStream())
            return
        }
        Coroutine.async(coroutineScope, executeContext = IO) {
            val decodeResult = runScriptWithContext(coroutineContext) {
                if (manga) {
                    ImageUtils.decode(
                        url.toString(),
                        responseBody!!.bytes(),
                        isCover = false,
                        source,
                        mangaBook
                    )?.inputStream()
                } else {
                    ImageUtils.decode(
                        analyzedUrl.toStringUrl(), responseBody!!.byteStream(),
                        isCover = true, source
                    )
                }
            }
            onStreamReady(decodeResult)
        }.onError { error ->
            responseBody?.close()
            callback?.onLoadFailed(error as? Exception ?: IOException("图片解码失败", error))
        }
    }

    private fun onStreamReady(inputStream: InputStream?) {
        if (inputStream == null) {
            if (!manga) {
                failUrl.add(url.toStringUrl())
            }
            callback?.onLoadFailed(NoStackTraceException("封面二次解密失败"))
        } else {
            val contentLength: Long =
                if (inputStream is ByteArrayInputStream) inputStream.available().toLong()
                else responseBody!!.contentLength()
            stream = ContentLengthInputStream.obtain(inputStream, contentLength)
            callback?.onDataReady(stream)
        }
    }

}
