package io.legado.app.help.glide

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import com.bumptech.glide.Glide
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.Resource
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import io.legado.app.help.manga.MangaSuperResolution
import io.legado.app.help.manga.SuperResolutionTiles
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap

class MangaSuperResolutionTransformation(
    private val prefetchCancelled: (() -> Boolean)? = null,
    private val colorTransformation: Transformation<Bitmap>? = null,
    private val visibleCancelled: (() -> Boolean)? = null,
) : Transformation<Bitmap> {
    override fun transform(
        context: Context,
        resource: Resource<Bitmap>,
        outWidth: Int,
        outHeight: Int,
    ): Resource<Bitmap> {
        val source = resource.get()
        val enhanced = MangaSuperResolution.enhance(source, prefetchCancelled, visibleCancelled)
        val enhancedResource = if (enhanced === source) resource
        else BitmapResource(enhanced, Glide.get(context).bitmapPool)
        var result: Resource<Bitmap>? = null
        try {
            result = colorTransformation?.transform(context, enhancedResource, outWidth, outHeight)
                ?: enhancedResource
            if (enhanced !== source) {
                val bitmap = result.get()
                enhancedBitmaps[bitmap] = bitmap.generationId
            }
            return result
        } finally {
            if (enhancedResource !== resource && enhancedResource !== result) {
                enhancedResource.recycle()
            }
        }
    }

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update(SuperResolutionTiles.MODEL_VERSION.toByteArray(Charsets.UTF_8))
        colorTransformation?.updateDiskCacheKey(messageDigest)
    }

    override fun equals(other: Any?) = other is MangaSuperResolutionTransformation &&
        prefetchCancelled === other.prefetchCancelled &&
        visibleCancelled === other.visibleCancelled &&
        colorTransformation == other.colorTransformation

    override fun hashCode(): Int {
        var result = SuperResolutionTiles.MODEL_VERSION.hashCode()
        result = 31 * result + System.identityHashCode(prefetchCancelled)
        result = 31 * result + System.identityHashCode(visibleCancelled)
        return 31 * result + colorTransformation.hashCode()
    }

    companion object {
        // The generation changes when Glide reuses a bitmap for different pixels.
        private val enhancedBitmaps = Collections.synchronizedMap(WeakHashMap<Bitmap, Int>())

        fun isEnhanced(drawable: Drawable?): Boolean {
            val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: return false
            return enhancedBitmaps[bitmap] == bitmap.generationId
        }
    }
}
