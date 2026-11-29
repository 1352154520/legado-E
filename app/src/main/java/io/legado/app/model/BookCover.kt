package io.legado.app.model

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.annotation.Keep
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.signature.ObjectKey
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.BaseSource
import io.legado.app.data.entities.Book
import io.legado.app.help.CacheManager
import io.legado.app.help.DefaultData
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.help.glide.BlurTransformation
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.MangaSuperResolutionTransformation
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.model.analyzeRule.AnalyzeRule
import io.legado.app.model.analyzeRule.AnalyzeRule.Companion.setCoroutineContext
import io.legado.app.model.analyzeRule.AnalyzeUrl
import io.legado.app.utils.BitmapUtils
import io.legado.app.utils.GSON
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefString
import io.legado.app.utils.isAbsUrl
import kotlinx.coroutines.currentCoroutineContext
import splitties.init.appCtx
import java.io.File
import androidx.core.graphics.drawable.toDrawable

@Keep
@Suppress("ConstPropertyName")
object BookCover {

    private const val coverRuleConfigKey = "legadoCoverRuleConfig"
    const val configFileName = "coverRule.json"

    var drawBookName = true
        private set
    var drawBookAuthor = true
        private set
    lateinit var defaultDrawable: Drawable
        private set


    init {
        upDefaultCover()
    }

    @SuppressLint("UseCompatLoadingForDrawables")
    fun upDefaultCover() {
        var path: String?
        val isNightTheme = AppConfig.isNightTheme
        if (isNightTheme) {
            drawBookName = appCtx.getPrefBoolean(PreferKey.coverShowNameN, true)
            drawBookAuthor = appCtx.getPrefBoolean(PreferKey.coverShowAuthorN, true)
            path = appCtx.getPrefString(PreferKey.defaultCoverDark)
        } else {
            drawBookName = appCtx.getPrefBoolean(PreferKey.coverShowName, true)
            drawBookAuthor = appCtx.getPrefBoolean(PreferKey.coverShowAuthor, true)
            path = appCtx.getPrefString(PreferKey.defaultCover)
        }
        defaultDrawable = runCatching {
            BitmapUtils.decodeBitmap(path!!, 600, 900)!!.toDrawable(appCtx.resources)
        }.getOrDefault(appCtx.resources.getDrawable(R.drawable.image_cover_default, null))
    }

    /**
     * 加载封面
     */
    fun load(
        context: Context,
        path: String?,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
        onLoadFinish: (() -> Unit)? = null,
    ): RequestBuilder<Drawable> {
        if (AppConfig.useDefaultCover) {
            return ImageLoader.load(context, defaultDrawable)
                .centerCrop()
        }
        var options = RequestOptions().set(OkHttpModelLoader.loadOnlyWifiOption, loadOnlyWifi)
        if (sourceOrigin != null) {
            options = options.set(OkHttpModelLoader.sourceOriginOption, sourceOrigin)
        }
        var builder = ImageLoader.load(context, path)
            .apply(options)
        if (onLoadFinish != null) {
            builder = builder.addListener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable?>,
                    isFirstResource: Boolean,
                ): Boolean {
                    onLoadFinish.invoke()
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable?>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    onLoadFinish.invoke()
                    return false
                }
            })
        }
        return builder.placeholder(defaultDrawable)
            .error(defaultDrawable)
            .centerCrop()
    }

    /**
     * 加载漫画图片
     */
    fun loadManga(
        context: Context,
        path: String?,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
        transformation: Transformation<Bitmap>? = null,
        listener: RequestListener<Drawable>? = null,
        prefetchCancelled: (() -> Boolean)? = null,
        onEnhancementPending: ((Boolean) -> Unit)? = null,
        deferEnhancement: Boolean = false,
        originalAlreadyVisible: Boolean = false,
        visibleCancelled: (() -> Boolean)? = null,
    ): RequestBuilder<Drawable> {
        val embeddedImage = path?.startsWith("data:", ignoreCase = true) == true
        val vectorImage = path?.substringBefore('?')?.substringBefore(",{")?.endsWith(".svg", ignoreCase = true) == true
        val embeddedSvg = embeddedImage && path?.startsWith("data:image/svg", ignoreCase = true) == true
        val superResolution = !deferEnhancement && !embeddedSvg && !vectorImage &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && ReadManga.superResolutionEnabled
        val imagePath = if (embeddedImage) path else cachedMangaPath(path, sourceOrigin)
        val original = ImageLoader.load(context, imagePath)
            .apply(mangaOptions(loadOnlyWifi, sourceOrigin, imagePath.isAbsUrl()))
            .override(context.resources.displayMetrics.widthPixels.coerceAtMost(1440), 8192)
            .downsample(DownsampleStrategy.CENTER_INSIDE)
            .disallowHardwareConfig()
            .diskCacheStrategy(if (embeddedImage) DiskCacheStrategy.RESOURCE else DiskCacheStrategy.ALL)
        if (transformation != null) original.transform(transformation)
        if (!superResolution) return if (listener == null) original else original.addListener(listener)
        val ai = MangaSuperResolutionTransformation(prefetchCancelled, transformation, visibleCancelled)
        // The original can use the resource cache. AI results use their own bounded
        // cache so a temporary fallback is never saved as an enhanced image.
        val enhanced = original.clone().priority(Priority.LOW)
            .skipMemoryCache(true)
            .diskCacheStrategy(DiskCacheStrategy.DATA)
        enhanced.transform(ai)
        if (prefetchCancelled != null) return enhanced
        if (onEnhancementPending != null) {
            onEnhancementPending(true)
            enhanced.addListener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean
                ): Boolean {
                    onEnhancementPending(false)
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable, model: Any, target: Target<Drawable>?,
                    dataSource: DataSource, isFirstResource: Boolean
                ): Boolean {
                    onEnhancementPending(false)
                    return false
                }
            })
        }
        if (listener != null) {
            var failedRequests = 0
            val pairedListener = object : RequestListener<Drawable> by listener {
                override fun onLoadFailed(
                    e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean
                ): Boolean {
                    failedRequests++
                    return failedRequests < 2 || listener.onLoadFailed(e, model, target, isFirstResource)
                }
            }
            original.addListener(pairedListener)
            enhanced.addListener(pairedListener)
        }
        return if (originalAlreadyVisible) enhanced else enhanced.thumbnail(original.priority(Priority.HIGH))
    }

    fun preloadManga(
        context: Context,
        path: String?,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
    ): RequestBuilder<File?>? {
        val imagePath = cachedMangaPath(path, sourceOrigin)
        if (!imagePath.isAbsUrl()) return null
        return Glide.with(context)
            .downloadOnly()
            .priority(Priority.LOW)
            .apply(mangaOptions(loadOnlyWifi, sourceOrigin, networkImage = true))
            .load(imagePath)
    }

    private fun mangaOptions(loadOnlyWifi: Boolean, sourceOrigin: String?, networkImage: Boolean): RequestOptions {
        val options = RequestOptions().set(OkHttpModelLoader.loadOnlyWifiOption, loadOnlyWifi)
            .set(OkHttpModelLoader.mangaOption, true)
        if (sourceOrigin != null) {
            options.set(OkHttpModelLoader.sourceOriginOption, sourceOrigin)
        }
        if (networkImage) {
            val bookUrl = ReadManga.book?.takeIf { it.origin == sourceOrigin }?.bookUrl.orEmpty()
            val origin = sourceOrigin.orEmpty()
            options.signature(ObjectKey("manga:${origin.length}:$origin$bookUrl"))
        }
        return options
    }

    private fun cachedMangaPath(path: String?, origin: String?): String? {
        if (path.isNullOrBlank()) return path
        val book = ReadManga.book?.takeIf { !it.isLocal && it.origin == origin } ?: return path
        val file = BookHelp.getImage(book, path)
        return if (file.isFile && file.length() > 0L) file.absolutePath else path
    }

    /**
     * 加载模糊封面
     */
    fun loadBlur(
        context: Context,
        path: String?,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
    ): RequestBuilder<Drawable> {
        val loadBlur = ImageLoader.load(context, defaultDrawable)
            .transform(BlurTransformation(25), CenterCrop())
        if (AppConfig.useDefaultCover) {
            return loadBlur
        }
        var options = RequestOptions().set(OkHttpModelLoader.loadOnlyWifiOption, loadOnlyWifi)
        if (sourceOrigin != null) {
            options = options.set(OkHttpModelLoader.sourceOriginOption, sourceOrigin)
        }
        return ImageLoader.load(context, path)
            .apply(options)
            .transform(BlurTransformation(25), CenterCrop())
            .transition(DrawableTransitionOptions.withCrossFade(1500))
            .thumbnail(loadBlur)
    }

    fun getCoverRule(): CoverRule {
        return getConfig() ?: DefaultData.coverRule
    }

    fun getConfig(): CoverRule? {
        return GSON.fromJsonObject<CoverRule>(CacheManager.get(coverRuleConfigKey))
            .getOrNull()
    }

    suspend fun searchCover(book: Book): String? {
        val config = getCoverRule()
        if (!config.enable || config.searchUrl.isBlank() || config.coverRule.isBlank()) {
            return null
        }
        val analyzeUrl = AnalyzeUrl(
            config.searchUrl,
            book.name,
            source = config,
            coroutineContext = currentCoroutineContext(),
            hasLoginHeader = false
        )
        val res = analyzeUrl.getStrResponseAwait()
        val analyzeRule = AnalyzeRule(book, config)
        analyzeRule.setCoroutineContext(currentCoroutineContext())
        analyzeRule.setContent(res.body)
        analyzeRule.setRedirectUrl(res.url)
        return analyzeRule.getString(config.coverRule, isUrl = true)
    }

    fun saveCoverRule(config: CoverRule) {
        val json = GSON.toJson(config)
        saveCoverRule(json)
    }

    fun saveCoverRule(json: String) {
        CacheManager.put(coverRuleConfigKey, json)
    }

    fun delCoverRule() {
        CacheManager.delete(coverRuleConfigKey)
    }

    @Keep
    data class CoverRule(
        var enable: Boolean = true,
        var searchUrl: String,
        var coverRule: String,
        override var concurrentRate: String? = null,
        override var loginUrl: String? = null,
        override var loginUi: String? = null,
        override var header: String? = null,
        override var jsLib: String? = null,
        override var enabledCookieJar: Boolean? = false,
    ) : BaseSource {

        override fun getTag(): String {
            return "CoverRule"
        }

        override fun getKey(): String {
            return searchUrl
        }
    }

}
