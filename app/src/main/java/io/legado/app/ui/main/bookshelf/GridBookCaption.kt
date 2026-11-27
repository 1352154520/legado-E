package io.legado.app.ui.main.bookshelf

import io.legado.app.help.book.cbzChapterDisplayTitle

import androidx.core.view.isVisible
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ItemBookshelfGridBinding
import io.legado.app.lib.theme.backgroundColor
import io.legado.app.lib.theme.getPrimaryTextColor
import io.legado.app.lib.theme.getSecondaryTextColor
import io.legado.app.utils.ColorUtils

internal fun ItemBookshelfGridBinding.bindCaption(book: Book, showName: Boolean) {
    val context = root.context
    val lightSurface = ColorUtils.isColorLight(context.backgroundColor)
    tvName.isVisible = showName
    tvName.text = book.name
    tvName.setTextColor(context.getPrimaryTextColor(lightSurface))
    tvProgress.isVisible = showName
    tvProgress.text = book.cbzChapterDisplayTitle(book.durChapterTitle).orEmpty()
    tvProgress.setTextColor(context.getSecondaryTextColor(lightSurface))
}
