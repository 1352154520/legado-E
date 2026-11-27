package io.legado.app.ui.book.manga.recyclerview

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.util.TypedValue
import androidx.appcompat.widget.AppCompatImageView
import androidx.swiperefreshlayout.widget.CircularProgressDrawable
import io.legado.app.help.glide.MangaSuperResolutionTransformation

class MangaPageImageView(context: Context, attrs: AttributeSet?) :
    AppCompatImageView(context, attrs) {

    private var showBadge = false
    private var enhancementPending = false
    private var spinner: CircularProgressDrawable? = null
    private val density = resources.displayMetrics.density
    private val imageBounds = RectF()
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99000000.toInt()
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.DEFAULT_BOLD
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics
        )
    }
    private val textMetrics = textPaint.fontMetrics
    private val badgeWidth = textPaint.measureText(LABEL) + 8f * density
    private val badgeHeight = textMetrics.descent - textMetrics.ascent + 4f * density

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        val enhanced = MangaSuperResolutionTransformation.isEnhanced(drawable)
        if (showBadge != enhanced) {
            showBadge = enhanced
            invalidate()
        }
        updateSpinner()
    }

    fun setEnhancementPending(pending: Boolean) {
        if (enhancementPending == pending) return
        enhancementPending = pending
        updateSpinner()
        invalidate()
    }

    private fun updateSpinner() {
        if (!isAttachedToWindow || windowVisibility != VISIBLE ||
            !enhancementPending || drawable == null || showBadge
        ) {
            if (spinner?.isRunning == true) {
                spinner?.stop()
            }
            return
        }
        val indicator = spinner ?: CircularProgressDrawable(context).apply {
            setColorSchemeColors(Color.WHITE)
            strokeWidth = 1.5f * density
            centerRadius = 4.5f * density
            callback = this@MangaPageImageView
        }.also { spinner = it }
        if (!indicator.isRunning) {
            indicator.start()
        }
    }

    override fun verifyDrawable(who: Drawable): Boolean =
        who === spinner || super.verifyDrawable(who)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSpinner()
    }

    override fun onDetachedFromWindow() {
        spinner?.stop()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateSpinner()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val indicator = spinner?.takeIf { it.isRunning }
        if (!showBadge && indicator == null) return
        val image = drawable ?: return
        imageBounds.set(image.bounds)
        imageMatrix.mapRect(imageBounds)
        imageBounds.offset(paddingLeft.toFloat(), paddingTop.toFloat())
        if (!imageBounds.intersect(0f, 0f, width.toFloat(), height.toFloat())) return

        val inset = 6f * density
        val statusWidth = if (showBadge) badgeWidth else badgeHeight
        if (imageBounds.width() < statusWidth + 2 * inset ||
            imageBounds.height() < badgeHeight + 2 * inset
        ) return
        val right = imageBounds.right - inset
        val bottom = imageBounds.bottom - inset
        val left = right - statusWidth
        val top = bottom - badgeHeight
        val corner = 4f * density
        canvas.drawRoundRect(left, top, right, bottom, corner, corner, badgePaint)
        if (showBadge) {
            canvas.drawText(LABEL, left + 4f * density, top + 2f * density - textMetrics.ascent, textPaint)
        } else {
            indicator?.setBounds(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())
            indicator?.draw(canvas)
        }
    }

    private companion object {
        const val LABEL = "HD+"
    }
}
