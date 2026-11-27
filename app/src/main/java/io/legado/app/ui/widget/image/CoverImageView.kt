package io.legado.app.ui.widget.image

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.withStyledAttributes
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.RequestOptions
import com.bumptech.glide.request.target.Target
import io.legado.app.R
import io.legado.app.constant.AppPattern
import io.legado.app.help.config.AppConfig
import io.legado.app.help.glide.ImageLoader
import io.legado.app.help.glide.OkHttpModelLoader
import io.legado.app.lib.theme.accentColor
import io.legado.app.model.BookCover
import android.view.ViewOutlineProvider
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.SearchBook
import io.legado.app.lib.theme.backgroundColor

/**
 * 封面
 */
@Suppress("unused")
class CoverImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {
    private var tallBookCover = false
    private var reloadCoverOnResize = false
    private var layoutCoverRequest: RequestBuilder<Drawable>? = null
    private var requestedCoverWidth = 0
    private var requestedCoverHeight = 0

    init {
        context.withStyledAttributes(attrs, R.styleable.CoverImageView) {
            tallBookCover = getBoolean(R.styleable.CoverImageView_tallBookCover, false)
            reloadCoverOnResize = getBoolean(R.styleable.CoverImageView_reloadCoverOnResize, false)
        }
    }

    private var showFallbackTitle = false
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val authorPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        textAlign = Paint.Align.CENTER
    }
    private val fontMetrics = Paint.FontMetrics()
    var bitmapPath: String? = null
        private set
    private var name: String? = null
    private var author: String? = null
    private val drawBookName = BookCover.drawBookName
    private val drawBookAuthor by lazy { BookCover.drawBookAuthor }

    override fun setLayoutParams(params: ViewGroup.LayoutParams?) {
        if (params != null) {
            val width = params.width
            if (width >= 0) {
                params.height = coverHeight(width)
            } else {
                params.height = ViewGroup.LayoutParams.WRAP_CONTENT
            }
        }
        super.setLayoutParams(params)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredWidth = MeasureSpec.getSize(widthMeasureSpec)
        val measuredHeight = coverHeight(measuredWidth)
        super.onMeasure(
            widthMeasureSpec,
            MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        )
    }

    private fun coverHeight(width: Int): Int =
        if (tallBookCover) width * 3 / 2 else width * 4 / 3

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        loadCoverAtLayoutSize()
    }

    private fun loadCoverAtLayoutSize() {
        val request = layoutCoverRequest ?: return
        val coverWidth = width - paddingLeft - paddingRight
        val coverHeight = height - paddingTop - paddingBottom
        if (coverWidth <= 0 || coverHeight <= 0 ||
            (coverWidth == requestedCoverWidth && coverHeight == requestedCoverHeight)
        ) return

        requestedCoverWidth = coverWidth
        requestedCoverHeight = coverHeight
        request.clone().override(coverWidth, coverHeight).into(this)
    }

    private fun showCover(request: RequestBuilder<Drawable>) {
        if (!reloadCoverOnResize) {
            request.into(this)
            return
        }

        // The grid can resize existing holders without binding the book again.
        layoutCoverRequest = request
        requestedCoverWidth = 0
        requestedCoverHeight = 0
        if (isLaidOut && !isLayoutRequested && width > 0 && height > 0) {
            loadCoverAtLayoutSize()
        } else {
            Glide.with(context).clear(this)
            setImageDrawable(BookCover.defaultDrawable)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, w, h, 12f)
            }
        }
        clipToOutline = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!drawBookName || (!AppConfig.useDefaultCover && !showFallbackTitle)) return
        val title = name ?: return
        if (width <= 0 || height <= 0) return
        val outlineColor = context.backgroundColor
        val textColor = context.accentColor
        val coverWidth = width.toFloat()
        val coverHeight = height.toFloat()
        var x = coverWidth * 0.2f
        var y = coverHeight * 0.2f
        var column = 0
        var offset = 0
        var lineHeight = setTextSize(titlePaint, coverWidth / 7, 6f)
        val titleRight = coverWidth * if (drawBookAuthor) 0.7f else 0.92f
        while (offset < title.length && x <= titleRight && y <= coverHeight * 0.95f) {
            val end = offset + Character.charCount(title.codePointAt(offset))
            drawGlyph(canvas, title, offset, end, x, y, titlePaint, outlineColor, textColor)
            offset = end
            y += lineHeight
            if (y > coverHeight * 0.85f) {
                x += titlePaint.textSize
                column++
                lineHeight = setTextSize(titlePaint, coverWidth / 10, 6f)
                y = coverHeight * 0.2f + column * lineHeight
            }
        }

        if (!drawBookAuthor) return
        val byline = author ?: return
        lineHeight = setTextSize(authorPaint, coverWidth / 10, 5f)
        y = maxOf(coverHeight * 0.3f, coverHeight * 0.95f - byline.length * lineHeight)
        offset = 0
        while (offset < byline.length && y <= coverHeight * 0.95f) {
            val end = offset + Character.charCount(byline.codePointAt(offset))
            drawGlyph(canvas, byline, offset, end, coverWidth * 0.8f, y, authorPaint, outlineColor, textColor)
            offset = end
            y += lineHeight
        }
    }

    private fun setTextSize(paint: TextPaint, size: Float, strokeRatio: Float): Float {
        paint.textSize = size
        paint.strokeWidth = size / strokeRatio
        paint.getFontMetrics(fontMetrics)
        return (fontMetrics.descent - fontMetrics.ascent).coerceAtLeast(1f)
    }

    private fun drawGlyph(
        canvas: Canvas, text: String, start: Int, end: Int, x: Float, y: Float,
        paint: TextPaint, outlineColor: Int, textColor: Int
    ) {
        paint.color = outlineColor
        paint.style = Paint.Style.STROKE
        canvas.drawText(text, start, end, x, y, paint)
        paint.color = textColor
        paint.style = Paint.Style.FILL
        canvas.drawText(text, start, end, x, y, paint)
    }
    fun setHeight(height: Int) {
        val width = height * 3 / 4
        minimumWidth = width
    }

    private val glideListener by lazy {
        object : RequestListener<Drawable> {

            override fun onLoadFailed(
                e: GlideException?,
                model: Any?,
                target: Target<Drawable>,
                isFirstResource: Boolean
            ): Boolean {
                showFallbackTitle = true
                invalidate()
                return false
            }

            override fun onResourceReady(
                resource: Drawable,
                model: Any,
                target: Target<Drawable>?,
                dataSource: DataSource,
                isFirstResource: Boolean
            ): Boolean {
                showFallbackTitle = false
                invalidate()
                return false
            }

        }
    }

    fun load(
        searchBook: SearchBook,
        loadOnlyWifi: Boolean = false,
        fragment: Fragment? = null,
        lifecycle: Lifecycle? = null
    ) {
        load(searchBook.coverUrl, searchBook.name, searchBook.author, loadOnlyWifi, searchBook.origin, fragment, lifecycle)
    }

    fun load(
        book: Book,
        loadOnlyWifi: Boolean = false,
        fragment: Fragment? = null,
        lifecycle: Lifecycle? = null,
        onLoadFinish: (() -> Unit)? = null
    ) {
       load(book.getDisplayCover(), book.name, book.author, loadOnlyWifi, book.origin, fragment, lifecycle, onLoadFinish)
    }

    fun load(
        path: String? = null,
        name: String? = null,
        author: String? = null,
        loadOnlyWifi: Boolean = false,
        sourceOrigin: String? = null,
        fragment: Fragment? = null,
        lifecycle: Lifecycle? = null,
        onLoadFinish: (() -> Unit)? = null
    ) {
        this.author = author?.replace(AppPattern.bdRegex, "")?.trim()
        this.name = name?.replace(AppPattern.bdRegex, "")?.trim()
        this.bitmapPath = path
        showFallbackTitle = path.isNullOrBlank()
        invalidate()
        if (AppConfig.useDefaultCover) {
            showCover(ImageLoader.load(context, BookCover.defaultDrawable).centerCrop())
        } else {
            var options = RequestOptions().set(OkHttpModelLoader.loadOnlyWifiOption, loadOnlyWifi)
            if (sourceOrigin != null) {
                options = options.set(OkHttpModelLoader.sourceOriginOption, sourceOrigin)
            }
            var builder = if (fragment != null && lifecycle != null) {
                ImageLoader.load(fragment, lifecycle, path)
            } else {
                ImageLoader.load(context, path)//Glide自动识别http://,content://和file://
            }
            builder = builder.apply(options)
                .placeholder(BookCover.defaultDrawable)
                .error(BookCover.defaultDrawable)
                .listener(glideListener)
            if (onLoadFinish != null) {
                builder = builder.addListener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Drawable?>,
                        isFirstResource: Boolean
                    ): Boolean {
                        onLoadFinish.invoke()
                        return false
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>?,
                        dataSource: DataSource,
                        isFirstResource: Boolean
                    ): Boolean {
                        onLoadFinish.invoke()
                        return false
                    }
                })
            }
            showCover(builder.centerCrop())
        }
    }
}
