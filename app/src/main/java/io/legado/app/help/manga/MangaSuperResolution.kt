package io.legado.app.help.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import io.legado.app.constant.AppLog
import io.legado.app.model.ReadManga
import io.legado.app.help.glide.MangaSvgDecoder
import io.legado.app.utils.CompletedFile
import splitties.init.appCtx
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** One inference at a time; never materialize an entire CBZ/EPUB or rewrite originals. */
object MangaSuperResolution {
    private val lock = ReentrantLock()
    private val visibleRequests = AtomicInteger()
    val hasVisibleRequests: Boolean
        get() = visibleRequests.get() > 0
    private var model: SuperResolutionModel? = null
    private const val CACHE_LIMIT = 128L * 1024 * 1024
    private const val MODEL_SHA256 = "f7df5d44956717035549c24654bb1ab18abe2586037e760ffdbc5a335fa7bfe7"
    private val cacheDirectory get() = File(appCtx.cacheDir, "manga-super-resolution")

    fun enhance(
        source: Bitmap,
        prefetchCancelled: (() -> Boolean)? = null,
        visibleCancelled: (() -> Boolean)? = null,
    ): Bitmap {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !ReadManga.superResolutionEnabled) return source
        if (MangaSvgDecoder.isSvg(source) ||
            SuperResolutionTiles.outputScale(source.width, source.height, Long.MAX_VALUE) == null
        ) return source
        val displayWidth = appCtx.resources.displayMetrics.widthPixels
        val eligible = when (ReadManga.book?.readConfig?.mangaEnhancementScope) {
            0 -> source.width < displayWidth / 2
            1 -> source.width < displayWidth
            else -> true
        }
        if (!eligible) return source
        val prefetch = prefetchCancelled != null
        val start = System.nanoTime()
        val cancelled = {
            (prefetch && System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(12)) ||
                visibleCancelled?.invoke() == true ||
                (prefetch && (hasVisibleRequests || prefetchCancelled?.invoke() == true))
        }
        if (cancelled()) return source
        if (!prefetch) visibleRequests.incrementAndGet()
        var locked = false
        try {
            while (true) {
                checkInterrupted(cancelled)
                if (lock.tryLock(100, TimeUnit.MILLISECONDS)) break
            }
            locked = true
            val runtime = Runtime.getRuntime()
            val free = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
            // Leave room for other visible pages, ORT native allocations and Glide decoding.
            val budget = minOf(64L * 1024 * 1024, ((free - 48L * 1024 * 1024) / 3).coerceAtLeast(0))
            val scale = SuperResolutionTiles.outputScale(source.width, source.height, budget)
                ?: return source
            val outputWidth = (source.width * scale).toInt()
            val outputHeight = (source.height * scale).toInt()
            checkInterrupted(cancelled)
            val (key, opaque) = sourceKey(source, scale, cancelled)
            val fastCache = opaque && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            val legacy = File(cacheDirectory, "$key.png")
            val destination = if (fastCache) File(cacheDirectory, "$key.webp") else legacy
            val cached = if (destination.isFile) destination else legacy
            if (cached.isFile) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(cached.path, bounds)
                if (bounds.outWidth == outputWidth && bounds.outHeight == outputHeight) {
                    BitmapFactory.decodeFile(cached.path)?.let {
                        cached.setLastModified(System.currentTimeMillis())
                        return it
                    }
                }
                cached.delete()
            }
            val output = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            try {
                renderOnnx(source, output, scale, cancelled)
                checkInterrupted(cancelled)
            } catch (failure: Throwable) {
                output.recycle()
                throw failure
            }
            // Cache failures must not discard a successfully enhanced page.
            runCatching {
                CompletedFile.write(destination) { stream ->
                    val encoded = if (fastCache && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        output.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 0, stream)
                    } else {
                        output.compress(Bitmap.CompressFormat.PNG, 100, stream)
                    }
                    if (!encoded) throw IOException("Cannot encode AI image")
                }
                trimCache()
            }.onFailure { AppLog.put("AI 超分缓存失败", it) }
            return output
        } catch (_: CancellationException) {
            return source
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return source
        } catch (error: OutOfMemoryError) {
            if (locked) {
                runCatching { model?.close() }
                model = null
            }
            AppLog.put("AI 超分内存不足，已显示原图", error)
            return source
        } catch (error: LinkageError) {
            AppLog.put("此设备无法加载 AI 超分，已显示原图", error)
            return source
        } catch (error: Exception) {
            AppLog.put("AI 超分失败，已显示原图", error)
            return source
        } finally {
            if (locked) lock.unlock()
            if (!prefetch) visibleRequests.decrementAndGet()
        }
    }

    private fun renderOnnx(source: Bitmap, output: Bitmap, scale: Float, cancelled: () -> Boolean) {
        val network = model ?: loadModel().also { model = it }
        checkInterrupted(cancelled)
        val inputSize = SuperResolutionTiles.INPUT
        val modelOutputSize = SuperResolutionTiles.OUTPUT
        val pixels = IntArray(inputSize * inputSize)
        val row = IntArray(inputSize)
        val rgb = FloatArray(pixels.size * 3)
        val prediction = FloatArray(modelOutputSize * modelOutputSize)
        val enhanced = IntArray(modelOutputSize * modelOutputSize)
        for (tile in SuperResolutionTiles.tiles(source.width, source.height)) {
            checkInterrupted(cancelled)
            val left = tile.x - SuperResolutionTiles.BORDER
            val top = tile.y - SuperResolutionTiles.BORDER
            if (left >= 0 && top >= 0 && left + inputSize <= source.width && top + inputSize <= source.height) {
                source.getPixels(pixels, 0, inputSize, left, top, inputSize, inputSize)
            } else {
                SuperResolutionTiles.pixels(tile, source.width, source.height, pixels, row) { x, y, count, dest ->
                    source.getPixels(dest, 0, count, x, y, count, 1)
                }
            }
            network.predict(SuperResolutionTiles.rgb(pixels, rgb), prediction)
            SuperResolutionTiles.render(tile, pixels, prediction, scale, enhanced)
            val tileWidth = (tile.width * scale).toInt()
            val tileHeight = (tile.height * scale).toInt()
            val leftOut = (tile.x * scale).toInt()
            val topOut = (tile.y * scale).toInt()
            output.setPixels(enhanced, 0, tileWidth, leftOut, topOut,
                tileWidth, tileHeight)
        }
    }

    private fun loadModel(): SuperResolutionModel {
        val bytes = appCtx.assets.open("super_resolution/acnet-f8b8-hdn-x2.onnx").use { it.readBytes() }
        check(hex(MessageDigest.getInstance("SHA-256").digest(bytes)) == MODEL_SHA256) { "AI model checksum mismatch" }
        return SuperResolutionModel(bytes)
    }

    /** Content-derived keys also invalidate cached results when an image at the same URL changes. */
    private fun sourceKey(source: Bitmap, scale: Float, cancelled: () -> Boolean): Pair<String, Boolean> {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(SuperResolutionTiles.MODEL_VERSION.toByteArray(Charsets.UTF_8))
        hash.update(ByteBuffer.allocate(12).putInt(source.width).putInt(source.height).putFloat(scale).array())
        val rows = minOf(16, source.height)
        val pixels = IntArray(source.width * rows)
        val bytes = ByteBuffer.allocate(pixels.size * 4)
        val ints = bytes.asIntBuffer()
        var opaque = true
        for (y in 0 until source.height step rows) {
            checkInterrupted(cancelled)
            val count = minOf(rows, source.height - y)
            source.getPixels(pixels, 0, source.width, 0, y, source.width, count)
            val length = count * source.width
            if (opaque && source.hasAlpha()) {
                for (i in 0 until length) {
                    if (pixels[i] ushr 24 != 255) {
                        opaque = false
                        break
                    }
                }
            }
            ints.rewind()
            ints.put(pixels, 0, length)
            hash.update(bytes.array(), 0, length * 4)
        }
        return hex(hash.digest()) to opaque
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun checkInterrupted(cancelled: () -> Boolean) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (!ReadManga.superResolutionEnabled || cancelled()) throw CancellationException()
    }

    private fun trimCache() {
        val files = cacheDirectory.listFiles()?.filter { it.name.endsWith(".png") || it.name.endsWith(".webp") }.orEmpty()
        var bytes = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (bytes <= CACHE_LIMIT) break
            val length = file.length()
            if (file.delete()) bytes -= length
        }
    }
}
