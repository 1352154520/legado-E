package io.legado.app.data.entities

import io.legado.app.help.book.isLocal

data class BookProgress(
    val name: String,
    val author: String,
    val durChapterIndex: Int,
    val durChapterPos: Int,
    val durChapterTime: Long,
    val durChapterTitle: String?,
    val localEdition: Boolean? = null
) {

    fun isFurtherThan(other: BookProgress): Boolean =
        durChapterIndex > other.durChapterIndex ||
            (durChapterIndex == other.durChapterIndex && durChapterPos > other.durChapterPos)

    constructor(book: Book) : this(
        name = book.name,
        author = book.author,
        durChapterIndex = book.durChapterIndex,
        durChapterPos = book.durChapterPos,
        durChapterTime = book.durChapterTime,
        durChapterTitle = book.durChapterTitle,
        localEdition = book.isLocal
    )

}