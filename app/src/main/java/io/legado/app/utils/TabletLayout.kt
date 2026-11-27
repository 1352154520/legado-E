package io.legado.app.utils

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.view.ViewTreeObserver

internal fun Context.isWideTabletLandscape(width: Int): Boolean {
    val config = resources.configuration
    return config.smallestScreenWidthDp >= 600 &&
        config.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        width >= 720 * resources.displayMetrics.density
}

internal fun View.centerTabletContent(maxWidthDp: Int) {
    val start = paddingStart
    val end = paddingEnd
    updateTabletLayout { width, wide ->
        val extra = if (wide) {
            val maxWidth = (maxWidthDp * resources.displayMetrics.density).toInt()
            (width - start - end - maxWidth).coerceAtLeast(0) / 2
        } else {
            0
        }
        val changed = paddingStart != start + extra || paddingEnd != end + extra
        if (changed) {
            setPaddingRelative(start + extra, paddingTop, end + extra, paddingBottom)
        }
        changed
    }
}

/** Check the current window configuration even when the view's bounds did not change. */
internal fun View.updateTabletLayout(update: (width: Int, wide: Boolean) -> Boolean) {
    var previousWidth = -1
    var previousHeight = -1
    var previousDensity = -1
    var previousWide = false
    val listener = ViewTreeObserver.OnPreDrawListener {
        val width = width
        val height = height
        val density = resources.displayMetrics.densityDpi
        val wide = context.isWideTabletLandscape(width)
        if (width <= 0 || height <= 0 ||
            (width == previousWidth && height == previousHeight &&
                density == previousDensity && wide == previousWide)
        ) {
            return@OnPreDrawListener true
        }
        previousWidth = width
        previousHeight = height
        previousDensity = density
        previousWide = wide
        // Padding and span changes request another layout. Do not draw the old geometry.
        !update(width, wide)
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            previousWidth = -1
            view.viewTreeObserver.addOnPreDrawListener(listener)
        }

        override fun onViewDetachedFromWindow(view: View) {
            view.viewTreeObserver.removeOnPreDrawListener(listener)
        }
    })
    if (isAttachedToWindow) viewTreeObserver.addOnPreDrawListener(listener)
}
