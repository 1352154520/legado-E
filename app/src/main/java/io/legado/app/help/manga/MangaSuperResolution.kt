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
    private const val MODEL_SHA256 = "fd452a9cfe307954859d12661e40ff6cfe262794cc82f50e1706bb6de2416dc4"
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
        val hybrid = MtkMangaUpscaler.supported && ReadManga.book?.readConfig?.mangaNpuHybrid == true
        val prefetch = prefetchCancelled != null
        if (hybrid && prefetch) return source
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
            val key = (if (hybrid) MtkMangaUpscaler.cacheVersion else "") + sourceKey(source, scale, cancelled)
            val cached = File(cacheDirectory, "$key.png")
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
                if (hybrid) {
                    MtkMangaUpscaler.render(source, output) { checkInterrupted(cancelled) }
                } else {
                    renderOnnx(source, output, scale, cancelled)
                }
                checkInterrupted(cancelled)
            } catch (failure: Throwable) {
                output.recycle()
                throw failure
            }
            // Cache failures must not discard a successfully enhanced page.
            runCatching {
                CompletedFile.write(cached) {
                    if (!output.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Cannot encode AI image")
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
            SuperResolutionTiles.pixels(tile, source.width, source.height, pixels, row) { x, y, count, dest ->
                source.getPixels(dest, 0, count, x, y, count, 1)
            }
            network.predict(SuperResolutionTiles.rgb(pixels, rgb), prediction)
            SuperResolutionTiles.render(tile, pixels, prediction, scale, enhanced)
            val tileWidth = (tile.width * scale).toInt()
            val tileHeight = (tile.height * scale).toInt()
            output.setPixels(enhanced, 0, tileWidth, (tile.x * scale).toInt(), (tile.y * scale).toInt(),
                tileWidth, tileHeight)
        }
    }

    private fun loadModel(): SuperResolutionModel {
        val bytes = appCtx.assets.open("super_resolution/realesr-animevideov3-x2.onnx").use { it.readBytes() }
        check(hex(MessageDigest.getInstance("SHA-256").digest(bytes)) == MODEL_SHA256) { "AI model checksum mismatch" }
        // This device was benchmarked with the bundled model and Android runtime.
        val preferNnapi = Build.DEVICE == "dali" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        return SuperResolutionModel(bytes, preferNnapi)
    }

    /** Content-derived keys also invalidate cached results when an image at the same URL changes. */
    private fun sourceKey(source: Bitmap, scale: Float, cancelled: () -> Boolean): String {
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(SuperResolutionTiles.MODEL_VERSION.toByteArray(Charsets.UTF_8))
        hash.update(ByteBuffer.allocate(12).putInt(source.width).putInt(source.height).putFloat(scale).array())
        val pixels = IntArray(source.width)
        val row = ByteBuffer.allocate(source.width * 4)
        for (y in 0 until source.height) {
            checkInterrupted(cancelled)
            source.getPixels(pixels, 0, source.width, 0, y, source.width, 1)
            row.clear()
            for (pixel in pixels) row.putInt(pixel)
            hash.update(row.array())
        }
        return hex(hash.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun checkInterrupted(cancelled: () -> Boolean) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (!ReadManga.superResolutionEnabled || cancelled()) throw CancellationException()
    }

    private fun trimCache() {
        val files = cacheDirectory.listFiles()?.filter { it.name.endsWith(".png") }.orEmpty()
        var bytes = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (bytes <= CACHE_LIMIT) break
            val length = file.length()
            if (file.delete()) bytes -= length
        }
    }
}
