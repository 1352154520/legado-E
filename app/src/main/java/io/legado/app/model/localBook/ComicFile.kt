package io.legado.app.model.localBook

import io.legado.app.constant.BookType
import io.legado.app.constant.AppLog
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import io.legado.app.utils.AlphanumComparator
import io.legado.app.utils.FileUtils
import me.ag2s.epublib.util.zip.AndroidZipFile
import me.ag2s.epublib.util.zip.ComicInfo
import java.io.FilterInputStream
import java.io.InputStream

/** CBZ: retain only the directory in memory; images are streamed on demand. */
object ComicFile : BaseLocalBookParse {
    private const val PAGES_PER_CHAPTER = 10
    private val imageExtension = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
    // Reading and bookshelf-cover loading may alternate between two large archives.
    private val sessions = java.util.LinkedHashMap<String, Session>(2, 0.75f, true)

    private class Session(val bookUrl: String, val zip: AndroidZipFile) {
        val pages: List<String> = buildList {
            val entries = zip.entries() ?: error("无法读取漫画目录，文件可能已损坏")
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (!entry.isDirectory && !name.startsWith("__MACOSX/")
                    && !name.substringAfterLast('/').startsWith('.')
                    && name.substringAfterLast('.', "").lowercase() in imageExtension
                ) add(name)
            }
        }.sortedWith(AlphanumComparator)
        val info: ComicInfo = try {
            zip.getEntry("ComicInfo.xml")?.let { entry ->
                zip.getInputStream(entry).use { ComicInfo.read(it, pages.size) }
            } ?: ComicInfo()
        } catch (e: Exception) {
            AppLog.put("读取 ComicInfo.xml 失败，使用图片页码目录", e)
            ComicInfo()
        }
        private var readers = 0
        private var retired = false

        @Synchronized
        fun image(index: Int): InputStream? {
            val name = pages.getOrNull(index) ?: return null
            val entry = zip.getEntry(name) ?: return null
            val input = zip.getInputStream(entry) ?: return null
            readers++
            return object : FilterInputStream(input) {
                private var closed = false
                override fun close() {
                    synchronized(this@Session) {
                        if (closed) return
                        closed = true
                        try {
                            super.close()
                        } finally {
                            readers--
                            if (retired && readers == 0) zip.close()
                        }
                    }
                }
            }
        }

        @Synchronized
        fun retire() {
            retired = true
            if (readers == 0) zip.close()
        }
    }

    private fun session(book: Book): Session {
        sessions[book.bookUrl]?.let { return it }
        val descriptor = BookHelp.getBookPFD(book) ?: error("无法打开漫画文件")
        val zip = AndroidZipFile(descriptor, book.originName)
        val next = try {
            Session(book.bookUrl, zip).also {
                check(it.pages.isNotEmpty()) { "漫画压缩包中没有支持的图片" }
            }
        } catch (e: Exception) {
            zip.close()
            throw e
        }
        sessions[book.bookUrl] = next
        if (sessions.size > 2) {
            val eldest = sessions.entries.iterator().next()
            sessions.remove(eldest.key)
            eldest.value.retire()
        }
        return next
    }

    @Synchronized
    override fun upBookInfo(book: Book) {
        // Reimport must invalidate the previous directory even if the URI is unchanged.
        sessions.remove(book.bookUrl)?.retire()
        val source = session(book)
        // Preserve the approximate global page when upgrading the old 10-page directory
        // to ComicInfo bookmarks; chapter indexes alone no longer identify the same page.
        if (source.info.bookmarks.isNotEmpty()) {
            val oldChapter = appDb.bookChapterDao.getChapter(book.bookUrl, book.durChapterIndex)
            val start = oldChapter?.url?.removePrefix("cbz_")?.toIntOrNull()
            if (start != null && start in source.pages.indices) {
                val oldEnd = oldChapter?.end?.coerceIn(start.toLong() + 1, source.pages.size.toLong())
                    ?: minOf(start.toLong() + PAGES_PER_CHAPTER, source.pages.size.toLong())
                val page = (start.toLong() + book.durChapterPos.coerceAtLeast(0))
                    .coerceAtMost(oldEnd - 1).toInt()
                val bookmarks = source.info.bookmarks.keys.toList()
                val firstBookmark = bookmarks.first()
                val bookmarkIndex = bookmarks.indexOfLast { it <= page }
                if (bookmarkIndex < 0) {
                    book.durChapterIndex = page / PAGES_PER_CHAPTER
                    book.durChapterPos = page % PAGES_PER_CHAPTER
                } else {
                    val leadingChapters = (firstBookmark + PAGES_PER_CHAPTER - 1) / PAGES_PER_CHAPTER
                    book.durChapterIndex = leadingChapters + bookmarkIndex
                    book.durChapterPos = page - bookmarks[bookmarkIndex]
                }
            }
        }
        book.type = (book.type and BookType.text.inv()) or BookType.image
        if (source.info.title.isNotBlank()) book.name = source.info.title
        if (source.info.writer.isNotBlank()) book.author = source.info.writer
        book.intro = buildString {
            append("共 ${source.pages.size} 页（含封面）。")
            if (source.info.bookmarks.isNotEmpty()) append("按漫画原书签目录读取。")
            else append("按每段最多 $PAGES_PER_CHAPTER 页读取。")
            if (source.info.summary.isNotBlank()) append("\n\n").append(source.info.summary)
        }
        val cover = FileUtils.createFileIfNotExist(LocalBook.getCoverPath(book))
        source.image(0)?.use { input -> cover.outputStream().use { input.copyTo(it) } }
        book.coverUrl = cover.absolutePath
    }

    @Synchronized
    override fun getChapterList(book: Book): ArrayList<BookChapter> {
        val source = session(book)
        val count = source.pages.size
        val boundaries = source.info.bookmarks.keys.toMutableList().apply {
            if (firstOrNull() != 0) add(0, 0)
            add(count)
        }
        return ArrayList<BookChapter>().apply {
            for (group in 0 until boundaries.lastIndex) {
                val start = boundaries[group]
                val end = boundaries[group + 1]
                val title = source.info.bookmarks[start]
                var first = start
                while (first < end) {
                    val last = if (title != null) end else minOf(first + PAGES_PER_CHAPTER, end)
                    add(BookChapter().also {
                        it.bookUrl = book.bookUrl
                        it.index = size
                        it.url = "cbz_$first"
                        it.end = last.toLong()
                        it.title = if (title != null) {
                            "$title · 共${end - start}页（全书${start + 1}–$end 页）"
                        } else {
                            "第 ${first + 1}–$last 页 / 共 $count 页"
                        }
                    })
                    first = last
                }
            }
        }
    }

    @Synchronized
    override fun getContent(book: Book, chapter: BookChapter): String {
        val source = session(book)
        val first = chapter.url.removePrefix("cbz_").toInt()
        require(first >= 0 && first < source.pages.size) { "漫画页码超出范围" }
        return buildString {
            val end = minOf(source.pages.size,
                chapter.end?.toInt() ?: (first + PAGES_PER_CHAPTER))
            for (page in first until end) {
                // Numeric URLs avoid HTML escaping and URI normalization of ZIP entry names.
                append("<img src=\"cbz-page-").append(page).append("\">\n")
            }
        }
    }

    @Synchronized
    override fun getImage(book: Book, href: String): InputStream? {
        val index = href.removePrefix("cbz-page-").toIntOrNull() ?: return null
        return session(book).image(index)
    }
}
