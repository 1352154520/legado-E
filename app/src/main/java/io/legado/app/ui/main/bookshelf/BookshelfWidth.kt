package io.legado.app.ui.main.bookshelf

import android.content.res.Configuration
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.legado.app.help.config.AppConfig
import io.legado.app.utils.centerTabletContent
import io.legado.app.utils.updateTabletLayout

internal fun RecyclerView.adaptBookshelfWidth(layout: Int) {
    val grid = layoutManager as? GridLayoutManager
    if (grid == null) {
        centerTabletContent(840)
        return
    }
    if (layout < AppConfig.BOOKSHELF_LAYOUT_AUTO) return
    val compactColumns = grid.spanCount
    val portraitColumns = AppConfig.bookshelfPortraitColumns
    val landscapeColumns = AppConfig.bookshelfLandscapeColumns
    updateTabletLayout { width, wide ->
        val density = resources.displayMetrics.density
        val tabletWidth = resources.configuration.smallestScreenWidthDp >= 600 &&
            width >= 600 * density
        val columns = when {
            layout == AppConfig.BOOKSHELF_LAYOUT_CUSTOM -> {
                if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                    landscapeColumns
                } else {
                    portraitColumns
                }
            }
            wide -> 6
            tabletWidth -> {
                val availableWidth = width - paddingLeft - paddingRight
                val fittingColumns = (availableWidth / (156 * density)).toInt()
                fittingColumns.coerceIn(compactColumns, 10)
            }
            else -> compactColumns
        }
        val changed = grid.spanCount != columns
        if (changed) {
            grid.spanCount = columns
            invalidateItemDecorations()
        }
        changed
    }
}
