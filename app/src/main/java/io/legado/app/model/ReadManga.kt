package io.legado.app.model

import kotlinx.coroutines.flow.distinctUntilChanged

import io.legado.app.constant.AppLog
import io.legado.app.constant.BookType
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookProgress
import io.legado.app.data.entities.BookSource
import io.legado.app.data.entities.ReadRecord
import io.legado.app.help.AppWebDav
import io.legado.app.help.ConcurrentRateLimiter
import io.legado.app.help.book.BookHelp
import io.legado.app.help.book.ContentProcessor
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.isSameNameAuthor
import io.legado.app.help.book.readSimulating
import io.legado.app.help.book.removeType
import io.legado.app.help.book.simulatedTotalChapterNum
import io.legado.app.help.config.AppConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.help.globalExecutor
import io.legado.app.model.webBook.WebBook
import io.legado.app.ui.book.manga.entities.BaseMangaPage
import io.legado.app.ui.book.manga.entities.MangaChapter
import io.legado.app.ui.book.manga.entities.MangaContent
import io.legado.app.ui.book.manga.entities.MangaPage
import io.legado.app.ui.book.manga.entities.ReaderLoading
import io.legado.app.utils.mapIndexed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.min

@Suppress("MemberVisibilityCanBePrivate")
object ReadManga : CoroutineScope by MainScope() {
    var inBookshelf = false
    var book: Book? = null
    var superResolutionEnabled: Boolean
        get() = book?.readConfig?.mangaSuperResolution == true
        set(value) {
            val current = book ?: return
            current.config.mangaSuperResolution = value
            launch(IO) {
                runCatching { appDb.bookDao.saveReadConfig(current.bookUrl, current.readConfig) }
                    .onFailure { AppLog.put("保存本书超分设置失败", it) }
            }
        }
    val executor = globalExecutor
    fun updatePageSettings(update: Book.ReadConfig.() -> Unit) {
        val current = book ?: return
        current.config.update()
        launch(IO) { appDb.bookDao.saveReadConfig(current.bookUrl, current.readConfig) }
    }

    val enableMangaHorizontalScroll: Boolean
        get() = book?.readConfig?.enableMangaHorizontalScroll ?: AppConfig.enableMangaHorizontalScroll

    val disableHorizontalPageSnap: Boolean
        get() = book?.readConfig?.disableHorizontalPageSnap ?: AppConfig.disableHorizontalPageSnap

    val disableMangaPageAnim: Boolean
        get() = book?.readConfig?.disableMangaPageAnim ?: AppConfig.disableMangaPageAnim

    val hideMangaTitle: Boolean
        get() = book?.readConfig?.hideMangaTitle ?: AppConfig.hideMangaTitle

    val disableMangaScale: Boolean
        get() = book?.readConfig?.disableMangaScale ?: AppConfig.disableMangaScale

    val disableClickScroll: Boolean
        get() = book?.readConfig?.disableClickScroll ?: AppConfig.disableClickScroll
    var durChapterIndex = 0 //章节位置
    var chapterSize = 0//总章节
    var durChapterPos = 0
    var chapterChanged = false
    var prevMangaChapter: MangaChapter? = null
    var curMangaChapter: MangaChapter? = null
    var nextMangaChapter: MangaChapter? = null
    var bookSource: BookSource? = null
    var readStartTime: Long = System.currentTimeMillis()
    private val readRecord = ReadRecord()
    private val loadingChapters = hashMapOf<Int, Book>()
    var simulatedChapterSize = 0
    var mCallback: Callback? = null
    var preDownloadTask: Job? = null
    val downloadedChapters = hashSetOf<Int>()
    val downloadFailChapters = hashMapOf<Int, Int>()
    val downloadScope = CoroutineScope(SupervisorJob() + IO)
    private val progressSyncScope = MainScope()
    private val progressSyncLock = Mutex()
    val preDownloadSemaphore = Semaphore(2)
    var rateLimiter = ConcurrentRateLimiter(null)
    val mangaContents get() = buildMangaContent()
    val hasNextChapter get() = durChapterIndex < simulatedChapterSize - 1

    @Synchronized
    fun resetData(book: Book) {
        ReadManga.book = book
        readRecord.bookName = book.name
        readRecord.readTime = appDb.readRecordDao.getReadTime(book.name) ?: 0
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        simulatedChapterSize = if (book.readSimulating()) {
            book.simulatedTotalChapterNum()
        } else {
            chapterSize
        }
        durChapterIndex = book.durChapterIndex
        durChapterPos = book.durChapterPos
        clearMangaChapter()
        upWebBook(book)
        synchronized(this) {
            loadingChapters.clear()
            downloadedChapters.clear()
            downloadFailChapters.clear()
        }
    }

    @Synchronized
    fun upData(book: Book) {
        ReadManga.book = book
        chapterSize = appDb.bookChapterDao.getChapterCount(book.bookUrl)
        simulatedChapterSize = if (book.readSimulating()) {
            book.simulatedTotalChapterNum()
        } else {
            chapterSize
        }

        if (durChapterIndex != book.durChapterIndex) {
            durChapterIndex = book.durChapterIndex
            durChapterPos = book.durChapterPos
            clearMangaChapter()
        }
        upWebBook(book)
        synchronized(this) {
            loadingChapters.clear()
            downloadedChapters.clear()
            downloadFailChapters.clear()
        }
    }

    fun upWebBook(book: Book) {
        appDb.bookSourceDao.getBookSource(book.origin)?.let {
            bookSource = it
            rateLimiter = ConcurrentRateLimiter(it)
        } ?: let {
            bookSource = null
        }
    }

    fun clearMangaChapter() {
        prevMangaChapter = null
        curMangaChapter = null
        nextMangaChapter = null
    }

    //每次切换章节更新阅读记录
    fun upReadTime() {
        executor.execute {
            if (!AppConfig.enableReadRecord) {
                return@execute
            }
            readRecord.readTime = readRecord.readTime + System.currentTimeMillis() - readStartTime
            readStartTime = System.currentTimeMillis()
            readRecord.lastRead = System.currentTimeMillis()
            appDb.readRecordDao.insert(readRecord)
        }
    }

    @Synchronized
    private fun addLoading(index: Int, book: Book): Boolean {
        if (this.book !== book || loadingChapters[index] === book) return false
        loadingChapters[index] = book
        return true
    }

    @Synchronized
    private fun removeLoading(index: Int, book: Book) {
        if (loadingChapters[index] === book) loadingChapters.remove(index)
    }

    fun loadContent() {
        clearMangaChapter()
        loadContent(durChapterIndex)
        loadContent(durChapterIndex + 1)
        loadContent(durChapterIndex - 1)
    }

    fun loadOrUpContent() {
        if (curMangaChapter == null) {
            loadContent(durChapterIndex)
        } else {
            mCallback?.upContent()
        }
        if (nextMangaChapter == null) {
            loadContent(durChapterIndex + 1)
        }
        if (prevMangaChapter == null) {
            loadContent(durChapterIndex - 1)
        }
    }

    private fun loadContent(index: Int) {
        val book = book ?: return
        Coroutine.async {
            val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index) ?: return@async
            if (!addLoading(index, book)) return@async
            try {
                val content = BookHelp.getContent(book, chapter)
                if (content == null) download(book, chapter) else contentLoadFinish(book, chapter, content)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                AppLog.put("加载漫画章节失败", e)
                contentLoadFinish(book, chapter, null)
            } finally {
                if (!currentCoroutineContext().isActive) removeLoading(index, book)
            }
        }.onError {
            AppLog.put("加载正文出错\n${it.localizedMessage}")
        }
    }

    /**
     * 内容加载完成
     */
    private suspend fun contentLoadFinish(
        book: Book,
        chapter: BookChapter,
        content: String?,
        errorMsg: String = "加载内容失败"
    ) {
        try {
            if (this.book !== book || chapter.index !in durChapterIndex - 1..durChapterIndex + 1) return
            val mangaChapter = content?.let { getManageChapter(book, chapter, it) }
            withContext(Main.immediate) {
                if (this@ReadManga.book !== book) return@withContext
                val offset = chapter.index - durChapterIndex
                if (offset !in -1..1) return@withContext
                if (mangaChapter == null || (mangaChapter.imageCount == 0 && !chapter.isVolume)) {
                    if (offset == 0) {
                        mCallback?.loadFail(when {
                            content == null -> errorMsg
                            content.isEmpty() -> "正文内容为空"
                            else -> "正文没有图片"
                        })
                    }
                    return@withContext
                }
                when (offset) {
                    -1 -> prevMangaChapter = mangaChapter
                    0 -> curMangaChapter = mangaChapter
                    1 -> nextMangaChapter = mangaChapter
                }
                mCallback?.upContent()
            }
        } finally {
            removeLoading(chapter.index, book)
        }
    }

    private fun buildMangaContent(): MangaContent {
        val items = arrayListOf<BaseMangaPage>()
        var pos = 0
        var curFinish = false
        var nextFinish = false
        prevMangaChapter?.let {
            pos += it.pages.size
            items.addAll(it.pages)
        }
        curMangaChapter?.let {
            curFinish = true
            items.addAll(it.pages)
            val pageIndex = if (it.imageCount > 0) {
                durChapterPos.coerceIn(0, it.imageCount - 1)
            } else {
                0
            }
            pos += pageIndex
            if (it.imageCount > 0 && it.pages.firstOrNull() is ReaderLoading) {
                pos++
            }
        }
        nextMangaChapter?.let {
            nextFinish = true
            items.addAll(it.pages)
        }
        return MangaContent(pos, items, curFinish, nextFinish)
    }

    /**
     * 加载下一章
     */
    fun moveToNextChapter(toFirst: Boolean = false, pageIndex: Int? = null): Boolean {
        if (durChapterIndex < simulatedChapterSize - 1) {
            if (toFirst) {
                mCallback?.showLoading()
                durChapterPos = 0
            }
            pageIndex?.let { durChapterPos = it }
            durChapterIndex++
            prevMangaChapter = curMangaChapter
            curMangaChapter = nextMangaChapter
            nextMangaChapter = null
            if (curMangaChapter == null) {
                mCallback?.startLoad()
                loadContent(durChapterIndex)
            } else {
                mCallback?.upContent()
            }
            loadContent(durChapterIndex + 1)
            saveRead(positionChanged = true)
            AppLog.putDebug("moveToNextChapter-curPageChanged()")
            upReadTime()
            preDownload()
            return true
        } else {
            AppLog.putDebug("跳转下一章失败,没有下一章")
            return false
        }
    }

    fun moveToPrevChapter(toFirst: Boolean = false, pageIndex: Int? = null): Boolean {
        if (durChapterIndex > 0) {
            if (toFirst) {
                mCallback?.showLoading()
                durChapterPos = 0
            }
            pageIndex?.let { durChapterPos = it }
            durChapterIndex--
            nextMangaChapter = curMangaChapter
            curMangaChapter = prevMangaChapter
            prevMangaChapter = null
            if (curMangaChapter == null) {
                loadContent(durChapterIndex)
            } else {
                mCallback?.upContent()
            }
            loadContent(durChapterIndex - 1)
            saveRead(positionChanged = true)
            return true
        }
        return false
    }

    fun curPageChanged() {
        book?.durChapterTime = System.currentTimeMillis()
        upReadTime()
        preDownload()
    }

    fun saveRead(pageChanged: Boolean = false, syncOnPause: Boolean = false, positionChanged: Boolean = false) {
        val book = book ?: return
        val chapterIndex = durChapterIndex
        val pageIndex = durChapterPos.coerceAtLeast(0)
        if (positionChanged) book.durChapterTime = System.currentTimeMillis()
        val watchedAt = book.durChapterTime
        executor.execute {
            kotlin.runCatching {
                book.lastCheckCount = 0
                val chapterChanged = book.durChapterIndex != chapterIndex
                book.durChapterIndex = chapterIndex
                book.durChapterPos = pageIndex
                if (!pageChanged || chapterChanged) {
                    appDb.bookChapterDao.getChapter(book.bookUrl, chapterIndex)?.let {
                        book.durChapterTitle = it.getDisplayTitle(
                            ContentProcessor.get(book.name, book.origin).getTitleReplaceRules(),
                            book.getUseReplaceRule(),
                            replaceBook = book.toReplaceBook()
                        )
                    }
                }
                appDb.bookDao.saveMangaProgress(
                    book.bookUrl, watchedAt, chapterIndex, pageIndex, book.durChapterTitle
                )
                if (syncOnPause && AppConfig.syncBookProgress) {
                    val savedProgress = BookProgress(book).copy(durChapterTime = watchedAt)
                    val bookUrl = book.bookUrl
                    progressSyncScope.launch {
                        progressSyncLock.withLock {
                            withContext(IO) {
                                val remote = try {
                                    AppWebDav.getBookProgress(book)
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    AppLog.put("读取云端漫画进度失败", e)
                                    return@withContext
                                }
                                if (remote == null || savedProgress.isFurtherThan(remote)) {
                                    AppWebDav.uploadBookProgress(savedProgress) {
                                        appDb.bookDao.upSyncTime(bookUrl, System.currentTimeMillis())
                                    }
                                }
                            }
                        }
                    }
                }
            }.onFailure {
                AppLog.put("保存漫画阅读进度信息出错\n$it", it)
            }
        }
    }

    private fun downloadNetworkContent(
        bookSource: BookSource,
        scope: CoroutineScope,
        chapter: BookChapter,
        book: Book,
        semaphore: Semaphore?,
        success: suspend (String) -> Unit = {},
        error: suspend () -> Unit = {},
        cancel: suspend () -> Unit = {},
    ) {
        WebBook.getContent(
            scope,
            bookSource,
            book,
            chapter,
            start = CoroutineStart.LAZY,
            executeContext = IO,
            semaphore = semaphore
        ).onSuccess { content ->
            success.invoke(content)
        }.onError {
            error.invoke()
        }.onCancel {
            cancel.invoke()
        }.start()
    }

    private fun preDownload() {
        if (book?.isLocal == true) return
        executor.execute {
            if (AppConfig.preDownloadNum < 2) {
                upToc()
                return@execute
            }
            preDownloadTask?.cancel()
            preDownloadTask = launch(IO) {
                //预下载
                launch {
                    val maxChapterIndex =
                        min(durChapterIndex + AppConfig.preDownloadNum, chapterSize)
                    for (i in durChapterIndex.plus(2)..maxChapterIndex) {
                        if (downloadedChapters.contains(i)) continue
                        if ((downloadFailChapters[i] ?: 0) >= 3) continue
                        downloadIndex(i)
                    }
                }
                launch {
                    val minChapterIndex = durChapterIndex - min(5, AppConfig.preDownloadNum)
                    for (i in durChapterIndex.minus(2) downTo minChapterIndex) {
                        if (downloadedChapters.contains(i)) continue
                        if ((downloadFailChapters[i] ?: 0) >= 3) continue
                        downloadIndex(i)
                    }
                }
            }
        }
    }

    fun cancelPreDownloadTask() {
        if (curMangaChapter != null && nextMangaChapter != null) {
            preDownloadTask?.cancel()
            downloadScope.coroutineContext.cancelChildren()
        }
    }

    private suspend fun downloadIndex(index: Int) {
        if (index < 0) return
        if (index > chapterSize - 1) {
            upToc()
            return
        }
        val book = book ?: return
        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, index) ?: return
        if (BookHelp.hasContent(book, chapter)) {
            downloadedChapters.add(chapter.index)
        } else {
            delay(1000)
            if (addLoading(index, book)) {
                download(book, chapter, preDownloadSemaphore)
            }
        }
    }

    /**
     * 获取正文
     */
    private suspend fun download(
        book: Book,
        chapter: BookChapter,
        semaphore: Semaphore? = null,
    ) {
        if (this.book !== book) return removeLoading(chapter.index, book)
        val bookSource = bookSource
        if (bookSource != null) {
            downloadNetworkContent(bookSource, downloadScope, chapter, book, semaphore, success = {
                if (this.book === book) {
                    downloadedChapters.add(chapter.index)
                    downloadFailChapters.remove(chapter.index)
                }
                contentLoadFinish(book, chapter, it)
            }, error = {
                if (this.book === book) {
                    downloadFailChapters[chapter.index] =
                        (downloadFailChapters[chapter.index] ?: 0) + 1
                }
                contentLoadFinish(book, chapter, null)
            }, cancel = {
                removeLoading(chapter.index, book)
            })
        } else {
            contentLoadFinish(book, chapter, null, "加载内容失败 没有书源")
        }
    }

    @Synchronized
    fun changeSource(newBook: Book, chapters: List<BookChapter>) {
        val oldBook = book
        oldBook?.migrateTo(newBook, chapters)
        newBook.removeType(BookType.updateError)
        appDb.runInTransaction {
            oldBook?.delete()
            appDb.bookDao.insert(newBook)
            appDb.bookChapterDao.insert(*chapters.toTypedArray())
        }
        resetData(newBook)
        loadContent()
    }

    @Synchronized
    fun upToc() {
        val bookSource = bookSource ?: return
        val book = book ?: return
        if (!book.canUpdate) return
        if (chapterSize - durChapterIndex - 1 >= 3) return
        if (System.currentTimeMillis() - book.lastCheckTime < 600000) return
        book.lastCheckTime = System.currentTimeMillis()
        val oldBook = book.copy()
        WebBook.getChapterList(this, bookSource, book).onSuccess(IO) { cList ->
            synchronized(this@ReadManga) {
                ensureActive()
                if (this@ReadManga.book !== book || cList.size <= chapterSize) return@onSuccess
                appDb.runInTransaction {
                    if (oldBook.bookUrl == book.bookUrl) {
                        appDb.bookDao.update(book)
                    } else {
                        appDb.bookDao.replace(oldBook, book)
                    }
                    appDb.bookChapterDao.delByBook(oldBook.bookUrl)
                    appDb.bookChapterDao.insert(*cList.toTypedArray())
                }
                if (oldBook.bookUrl != book.bookUrl) {
                    BookHelp.updateCacheFolder(oldBook, book)
                }
                onChapterListUpdated(book, false)
                nextMangaChapter ?: loadContent(durChapterIndex + 1)
            }
        }
    }

    fun syncProgress() {
        if (!AppConfig.syncBookProgress) return
        val book = book ?: return
        val local = BookProgress(book).copy(durChapterIndex = durChapterIndex, durChapterPos = durChapterPos)
        fun stillCurrent() = ReadManga.book === book && mCallback != null &&
            durChapterIndex == local.durChapterIndex && durChapterPos == local.durChapterPos &&
            book.durChapterTime == local.durChapterTime
        Coroutine.async(progressSyncScope) {
            progressSyncLock.withLock {
                val remote = AppWebDav.getBookProgress(book)
                if (remote == null || local.isFurtherThan(remote)) {
                    if (stillCurrent()) {
                        val chapter = appDb.bookChapterDao.getChapter(book.bookUrl, local.durChapterIndex)
                        AppWebDav.uploadBookProgress(local.copy(durChapterTitle = chapter?.title ?: local.durChapterTitle))
                    }
                    null
                } else {
                    if (remote.isFurtherThan(local)) {
                        val title = appDb.bookChapterDao.getChapter(book.bookUrl, local.durChapterIndex)?.title
                        local.copy(durChapterTitle = title ?: local.durChapterTitle) to remote
                    } else null
                }
            }
        }.onError {
            AppLog.put("同步漫画阅读进度失败", it)
        }.onSuccess { pair ->
            if (pair == null || !stillCurrent()) return@onSuccess
            val (current, remote) = pair
            if (remote.durChapterIndex !in 0 until chapterSize || remote.durChapterPos < 0) return@onSuccess
            if (!AppConfig.confirmProgressJump) {
                setProgress(remote)
            } else {
                mCallback?.confirmProgress(current, remote) { if (stillCurrent()) setProgress(remote) }
            }
        }
    }

    fun setProgress(progress: BookProgress) {
        if (progress.durChapterIndex !in 0 until chapterSize || progress.durChapterPos < 0) return
        book?.durChapterTime = progress.durChapterTime
        if (durChapterIndex != progress.durChapterIndex || durChapterPos != progress.durChapterPos) {
            mCallback?.showLoading()
            if (progress.durChapterIndex == durChapterIndex) {
                durChapterPos = progress.durChapterPos
                mCallback?.upContent()
            } else {
                durChapterIndex = progress.durChapterIndex
                durChapterPos = progress.durChapterPos
                loadContent()
            }
        }
        saveRead()
    }

    fun showLoading() {
        mCallback?.showLoading()
    }

    fun loadFail(msg: String, retry: Boolean = true) {
        mCallback?.loadFail(msg, retry)
    }

    @Synchronized
    fun onChapterListUpdated(newBook: Book, loadContent: Boolean = true) {
        if (newBook.isSameNameAuthor(book)) {
            book = newBook
            chapterSize = newBook.totalChapterNum
            simulatedChapterSize = newBook.simulatedTotalChapterNum()
            if (simulatedChapterSize > 0 && durChapterIndex > simulatedChapterSize - 1) {
                durChapterIndex = simulatedChapterSize - 1
            }
            if (mCallback == null) {
                clearMangaChapter()
            } else if (loadContent) {
                loadContent()
            }
        }
    }

    /**
     * 注册回调
     */
    fun register(cb: Callback) {
        mCallback = cb
    }

    /**
     * 取消注册回调
     */
    fun unregister(cb: Callback) {
        if (mCallback !== cb) return
        mCallback = null
        preDownloadTask?.cancel()
        preDownloadTask = null
        downloadScope.coroutineContext.cancelChildren()
        coroutineContext.cancelChildren()
    }

    private suspend fun getManageChapter(book: Book, chapter: BookChapter, content: String): MangaChapter {
        val localBook = book.takeIf { it.isLocal }
        val localRevision = localBook?.getVariable("localImageRevision")
        val totalChapters = chapterSize
        val list = BookHelp.flowImages(chapter, content)
            .distinctUntilChanged().mapIndexed { index, src ->
                MangaPage(
                    chapterIndex = chapter.index,
                    chapterSize = totalChapters,
                    mImageUrl = if (localBook != null) {
                        android.net.Uri.Builder().scheme("legado-manga").authority("image")
                            .appendQueryParameter("book", localBook.bookUrl)
                            .appendQueryParameter("revision", localRevision)
                            .appendQueryParameter("src", src).build().toString()
                    } else src,
                    index = index,
                    mChapterName = chapter.title
                )
            }.toList()

        val imageCount = list.size

        list.forEach {
            it.imageCount = imageCount
        }

        if (hideMangaTitle && imageCount > 0) {
            return MangaChapter(chapter, list, imageCount)
        }

        val pages = mutableListOf<BaseMangaPage>()

        if (imageCount == 0 && chapter.isVolume) {
            pages.add(ReaderLoading(chapter.index, -1, chapter.title, true))
        } else {
            pages.add(ReaderLoading(chapter.index, -1, "阅读 ${chapter.title}"))
            pages.addAll(list)
            pages.add(ReaderLoading(chapter.index, imageCount, "已读完 ${chapter.title}"))
        }

        return MangaChapter(chapter, pages, imageCount)
    }

    interface Callback {
        fun confirmProgress(current: BookProgress, remote: BookProgress, jump: () -> Unit)
        fun upContent()
        fun loadFail(msg: String, retry: Boolean = true)
        fun showLoading()
        fun startLoad()
    }
}
