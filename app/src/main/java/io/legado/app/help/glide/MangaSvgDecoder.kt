package io.legado.app.help.glide

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.ResourceDecoder
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.caverock.androidsvg.SVG
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.sqrt

/** Rasterize SVG pages on Glide's decode worker instead of replaying vectors on every frame. */
class MangaSvgDecoder(private val pool: BitmapPool) : ResourceDecoder<InputStream, Bitmap> {
    override fun handles(source: InputStream, options: Options): Boolean {
        if (options.get(OkHttpModelLoader.mangaOption) != true || !source.markSupported()) return false
        val prefix = ByteArray(2048)
        source.mark(prefix.size)
        val length = try {
            var count = 0
            while (count < prefix.size) {
                val read = source.read(prefix, count, prefix.size - count)
                if (read <= 0) break
                count += read
            }
            count
        } finally {
            source.reset()
        }
        val header = String(prefix, 0, length, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return header.startsWith("<svg") || (header.startsWith('<') && header.contains("<svg"))
    }

    override fun decode(source: InputStream, width: Int, height: Int, options: Options): Resource<Bitmap> {
        synchronized(decodeLock) {
            SVG.setInternalEntitiesEnabled(false)
            val svg = try {
                SVG.getFromInputStream(LimitedSvgStream(source))
            } catch (e: Exception) {
                throw IOException("无法解析漫画 SVG", e)
            }
            val ratio = svg.documentAspectRatio.takeIf { it.isFinite() && it > 0f } ?: 1f
            val targetWidth = width.takeIf { it > 0 }?.coerceAtMost(1080) ?: 1080
            val intrinsicWidth = svg.documentWidth.takeIf { it.isFinite() && it > 0f }
            val w = minOf(targetWidth.toFloat(), intrinsicWidth ?: targetWidth.toFloat())
            val h = w.toDouble() / ratio
            val scale = minOf(1.0, 4096.0 / h, sqrt(2_000_000.0 / (w * h)))
            val outputWidth = (w * scale).toInt().coerceAtLeast(1)
            val outputHeight = (h * scale).toInt().coerceAtLeast(1)
            if (svg.documentViewBox == null) {
                val originalWidth = intrinsicWidth ?: w
                val originalHeight = svg.documentHeight.takeIf { it.isFinite() && it > 0f }
                    ?: (originalWidth / ratio).takeIf { it.isFinite() && it > 0f } ?: originalWidth
                svg.setDocumentViewBox(0f, 0f, originalWidth, originalHeight)
            }
            svg.documentWidth = outputWidth.toFloat()
            svg.documentHeight = outputHeight.toFloat()
            val bitmap = pool.get(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            try {
                svg.renderToCanvas(Canvas(bitmap), RectF(0f, 0f, outputWidth.toFloat(), outputHeight.toFloat()))
                val resource = BitmapResource.obtain(bitmap, pool)!!
                svgBitmaps[bitmap] = true
                return object : Resource<Bitmap> by resource {
                    override fun recycle() {
                        svgBitmaps.remove(bitmap)
                        resource.recycle()
                    }
                }
            } catch (e: Throwable) {
                pool.put(bitmap)
                throw e
            }
        }
    }

    private class LimitedSvgStream(input: InputStream) : FilterInputStream(input) {
        private var remaining = 8 * 1024 * 1024
        override fun read(): Int {
            if (remaining <= 0) throw IOException("漫画 SVG 超出大小限制")
            return super.read().also { if (it >= 0) remaining-- }
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining <= 0) throw IOException("漫画 SVG 超出大小限制")
            return super.read(buffer, offset, minOf(length, remaining)).also {
                if (it > 0) remaining -= it
            }
        }
        override fun close() = Unit // Glide owns the input stream.
    }

    companion object {
        private val decodeLock = Any()
        private val svgBitmaps = Collections.synchronizedMap(WeakHashMap<Bitmap, Boolean>())

        fun isSvg(bitmap: Bitmap): Boolean = svgBitmaps.containsKey(bitmap)
    }
}
