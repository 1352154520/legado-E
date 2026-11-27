package io.legado.app.ui.book.manga.recyclerview

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.Glide
import com.bumptech.glide.load.Transformation
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import io.legado.app.help.glide.progress.ProgressManager
import io.legado.app.model.BookCover
import io.legado.app.model.ReadManga
import io.legado.app.utils.isAbsUrl
import io.legado.app.utils.printOnDebug

open class MangaVH<VB : ViewBinding>(val binding: VB, private val context: Context) :
    RecyclerView.ViewHolder(binding.root) {

    protected lateinit var mLoading: ProgressBar
    protected lateinit var mImage: MangaPageImageView
    protected lateinit var mProgress: TextView
    protected lateinit var mFlProgress: FrameLayout
    protected var mRetry: Button? = null

    private val minHeight = context.resources.displayMetrics.heightPixels * 2 / 3
    private var loadTimeout: Runnable? = null
    private var removeProgressListener: (() -> Unit)? = null
    @Volatile private var requestedPage: PageRequest? = null
    private var imageShown = false
    private var horizontal = false
    private var lastImage = false

    private companion object {
        val timeoutHandler = Handler(Looper.getMainLooper())
    }

    private data class PageRequest(
        val url: String,
        val origin: String?,
        val bookUrl: String?,
        val transformation: Transformation<Bitmap>?,
        val superResolution: Boolean,
    )

    fun recycleImage() {
        requestedPage = null
        imageShown = false
        clearLoadTracking()
        mImage.setEnhancementPending(false)
        Glide.with(context.applicationContext).clear(mImage)
    }

    private fun clearLoadTracking() {
        loadTimeout?.let(timeoutHandler::removeCallbacks)
        loadTimeout = null
        removeProgressListener?.invoke()
        removeProgressListener = null
    }

    fun initComponent(
        loading: ProgressBar,
        image: MangaPageImageView,
        progress: TextView,
        button: Button? = null,
        flProgress: FrameLayout,
    ) {
        mLoading = loading
        mImage = image
        mRetry = button
        mProgress = progress
        mFlProgress = flProgress
    }

    @SuppressLint("CheckResult")
    fun loadImageWithRetry(
        imageUrl: String,
        isHorizontal: Boolean,
        isLastImage: Boolean,
        transformation: Transformation<Bitmap>?
    ) {
        val book = ReadManga.book
        val page = PageRequest(
            imageUrl, book?.origin, book?.bookUrl, transformation, ReadManga.superResolutionEnabled
        )
        val layoutChanged = horizontal != isHorizontal || lastImage != isLastImage
        horizontal = isHorizontal
        lastImage = isLastImage
        if (requestedPage == page) {
            if (imageShown && mImage.drawable != null) {
                if (layoutChanged) layoutImage()
                return
            }
            if (loadTimeout != null) return
        }
        if (!isHorizontal && requestedPage?.url == imageUrl && itemView.height > 0) {
            // Keep the row from collapsing while Glide replaces the drawable.
            itemView.updateLayoutParams<ViewGroup.LayoutParams> { height = itemView.height }
        }
        clearLoadTracking()
        requestedPage = page
        imageShown = false
        mImage.setEnhancementPending(false)
        mFlProgress.isVisible = true
        mLoading.isVisible = true
        mRetry?.isGone = true
        mProgress.isVisible = true
        mProgress.text = "0%"
        if (imageUrl.isAbsUrl()) {
            removeProgressListener = ProgressManager.addListener(imageUrl) { complete, percentage, _, totalBytes ->
                @SuppressLint("SetTextI18n")
                mProgress.text = if (totalBytes > 0 || complete) "$percentage%" else "…"
            }
        }
        try {
            val activity = context as? Activity
            if (activity?.isDestroyed == true || activity?.isFinishing == true) {
                clearLoadTracking()
                return
            }
            val requests = Glide.with(context)
            // A retry needs a fresh listener even if Glide considers the requests equivalent.
            requests.clear(mImage)
            loadTimeout = Runnable {
                if (requestedPage !== page || imageShown) return@Runnable
                clearLoadTracking()
                if (activity?.isDestroyed != true && activity?.isFinishing != true) {
                    requests.clear(mImage)
                    showLoadError()
                }
            }.also { timeoutHandler.postDelayed(it, 35_000L) }
            BookCover.loadManga(
                context,
                imageUrl,
                sourceOrigin = page.origin,
                transformation = transformation,
                onEnhancementPending = { pending ->
                    if (requestedPage === page) mImage.setEnhancementPending(pending)
                },
                visibleCancelled = { requestedPage !== page },
                listener = object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Drawable>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        if (requestedPage !== page) return true
                        if (!imageShown) {
                            clearLoadTracking()
                            showLoadError()
                        }
                        return imageShown
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>?,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        if (requestedPage !== page) return true
                        if (imageShown) return false
                        imageShown = true
                        clearLoadTracking()
                        mFlProgress.isGone = true
                        layoutImage()
                        return false
                    }
                }
            ).into(mImage)
        } catch (e: Exception) {
            clearLoadTracking()
            e.printOnDebug()
            showLoadError()
        }

    }

    private fun layoutImage() {
        itemView.updateLayoutParams<ViewGroup.LayoutParams> {
            height = if (horizontal) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        val wrapImage = !horizontal && lastImage
        itemView.minimumHeight = if (wrapImage) minHeight else 0
        mImage.updateLayoutParams<FrameLayout.LayoutParams> {
            height = if (wrapImage) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            gravity = if (horizontal) Gravity.CENTER else Gravity.NO_GRAVITY
        }
        mImage.scaleType = if (horizontal) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.FIT_XY
    }

    private fun showLoadError() {
        mImage.setEnhancementPending(false)
        mFlProgress.isVisible = true
        mLoading.isGone = true
        mRetry?.isVisible = true
        mProgress.isGone = true
        itemView.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }
}
