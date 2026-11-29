package io.legado.app.ui.book.manga

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.activity.viewModels
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.target.Target.SIZE_ORIGINAL
import com.bumptech.glide.request.transition.Transition
import com.bumptech.glide.util.FixedPreloadSizeProvider
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.base.VMBaseActivity
import android.text.format.DateUtils
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.scale
import androidx.appcompat.app.AlertDialog
import io.legado.app.data.entities.BookProgress
import io.legado.app.help.book.cbzChapterDisplayTitle
import io.legado.app.constant.AppLog
import io.legado.app.constant.BookType
import io.legado.app.constant.EventBus
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.data.entities.BookSource
import io.legado.app.databinding.ActivityMangaBinding
import io.legado.app.databinding.ViewLoadMoreBinding
import io.legado.app.help.book.isImage
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.removeType
import io.legado.app.help.config.AppConfig
import io.legado.app.help.storage.Backup
import io.legado.app.lib.dialogs.alert
import io.legado.app.model.ReadManga
import io.legado.app.model.BookCover
import io.legado.app.help.manga.MangaSuperResolution
import io.legado.app.receiver.NetworkChangedListener
import io.legado.app.ui.book.changesource.ChangeBookSourceDialog
import io.legado.app.ui.book.info.BookInfoActivity
import io.legado.app.ui.book.manga.config.MangaColorFilterConfig
import io.legado.app.ui.book.manga.config.MangaColorFilterDialog
import io.legado.app.ui.book.manga.config.MangaEpaperDialog
import io.legado.app.ui.book.manga.config.MangaFooterConfig
import io.legado.app.ui.book.manga.config.MangaFooterSettingDialog
import io.legado.app.ui.book.manga.entities.BaseMangaPage
import io.legado.app.ui.book.manga.entities.MangaPage
import io.legado.app.ui.book.manga.entities.ReaderLoading
import io.legado.app.ui.book.manga.recyclerview.MangaAdapter
import io.legado.app.ui.book.manga.recyclerview.MangaLayoutManager
import io.legado.app.ui.book.manga.recyclerview.ScrollTimer
import io.legado.app.ui.book.read.MangaMenu
import io.legado.app.ui.book.read.ReadBookActivity.Companion.RESULT_DELETED
import io.legado.app.ui.book.toc.TocActivityResult
import io.legado.app.ui.widget.number.NumberPickerDialog
import io.legado.app.ui.widget.recycler.LoadMoreView
import io.legado.app.utils.GSON
import io.legado.app.utils.NetworkUtils
import io.legado.app.utils.StartActivityContract
import io.legado.app.utils.canScroll
import io.legado.app.utils.centerTabletContent
import io.legado.app.utils.fastBinarySearch
import io.legado.app.utils.findCenterViewPosition
import io.legado.app.utils.fromJsonObject
import io.legado.app.utils.getCompatColor
import io.legado.app.utils.gone
import io.legado.app.utils.observeEvent
import io.legado.app.utils.showDialogFragment
import io.legado.app.utils.toastOnUi
import io.legado.app.utils.toggleSystemBar
import io.legado.app.utils.viewbindingdelegate.viewBinding
import io.legado.app.utils.visible
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DecimalFormat
import kotlin.coroutines.resume
import kotlin.math.ceil

class ReadMangaActivity : VMBaseActivity<ActivityMangaBinding, ReadMangaViewModel>(),
    ReadManga.Callback, ChangeBookSourceDialog.CallBack, MangaMenu.CallBack,
    MangaColorFilterDialog.Callback, ScrollTimer.ScrollCallback, MangaEpaperDialog.Callback {

    private val mLayoutManager by lazy {
        MangaLayoutManager(this)
    }
    private val mAdapter: MangaAdapter by lazy {
        MangaAdapter(this)
    }

    private val mSizeProvider by lazy {
        FixedPreloadSizeProvider<Any>(resources.displayMetrics.widthPixels, SIZE_ORIGINAL)
    }

    private val mPagerSnapHelper: PagerSnapHelper by lazy {
        PagerSnapHelper()
    }

    private lateinit var mMangaFooterConfig: MangaFooterConfig
    private val mLabelBuilder by lazy { StringBuilder() }

    private var mMenu: Menu? = null

    private var mRecyclerViewPreloader: RecyclerViewPreloader<Any>? = null

    private val networkChangedListener by lazy {
        NetworkChangedListener(this)
    }

    private var progressDialog: AlertDialog? = null
    private var offeredProgress: Pair<String, BookProgress>? = null
    private var justInitData: Boolean = false
    private var reportedPage: MangaPage? = null
    private var enhancementWindow: EnhancementWindow? = null
    private var enhancementJob: Job? = null
    private var activePrefetchUrl: String? = null
    private val attemptedPrefetch = mutableSetOf<String>()
    private var readerResumed = false

    private data class EnhancementWindow(val bookUrl: String, val origin: String, val images: List<String>)
    private val mScrollTimer by lazy {
        ScrollTimer(this, binding.recyclerView, lifecycleScope).apply {
            setSpeed(AppConfig.mangaAutoPageSpeed)
        }
    }
    private var enableAutoScrollPage = false
    private var enableAutoScroll = false
    private val mLinearInterpolator by lazy {
        LinearInterpolator()
    }

    private val loadMoreView by lazy {
        LoadMoreView(this).apply {
            setBackgroundColor(getCompatColor(R.color.book_ant_10))
            setLoadingColor(R.color.white)
            setLoadingTextColor(R.color.white)
        }
    }

    //打开目录返回选择章节返回结果
    private val tocActivity = registerForActivityResult(TocActivityResult()) {
        it?.let {
            viewModel.openChapter(it[0] as Int, it[1] as Int)
        }
    }
    private val bookInfoActivity =
        registerForActivityResult(StartActivityContract(BookInfoActivity::class.java)) {
            if (it.resultCode == RESULT_OK) {
                setResult(RESULT_DELETED)
                super.finish()
            } else {
                ReadManga.loadOrUpContent()
            }
        }
    override val binding by viewBinding(ActivityMangaBinding::inflate)
    override val viewModel by viewModels<ReadMangaViewModel>()
    private val loadingViewVisible get() = binding.flLoading.isVisible

    private fun showReadingMenu() {
        if (!binding.mangaMenu.isVisible) {
            binding.mangaMenu.bringToFront()
            binding.mangaMenu.runMenuIn()
        }
    }

    private fun openChangeSource() {
        val book = ReadManga.book?.takeUnless { it.isLocal } ?: return
        binding.mangaMenu.runMenuOut()
        showDialogFragment(ChangeBookSourceDialog(book.name, book.author))
    }
    private val df by lazy {
        DecimalFormat("0.0%")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        upLayoutInDisplayCutoutMode()
        super.onCreate(savedInstanceState)
    }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        ReadManga.register(this)
        upSystemUiVisibility(false)
        initRecyclerView()
        binding.flLoading.setOnClickListener { showReadingMenu() }
        binding.tvRetry.setOnClickListener {
            binding.llLoading.isVisible = true
            binding.llRetry.isGone = true
            ReadManga.loadOrUpContent()
        }
        binding.pbLoading.isVisible = !AppConfig.isEInkMode
        mAdapter.addFooterView {
            ViewLoadMoreBinding.bind(loadMoreView)
        }
        loadMoreView.setOnClickListener {
            if (!loadMoreView.isLoading && ReadManga.hasNextChapter) {
                loadMoreView.startLoad()
                ReadManga.loadOrUpContent()
            }
        }
        loadMoreView.gone()
        mMangaFooterConfig =
            GSON.fromJsonObject<MangaFooterConfig>(AppConfig.mangaFooterConfig).getOrNull()
                ?: MangaFooterConfig()
    }

    override fun observeLiveBus() {
        observeEvent<MangaFooterConfig>(EventBus.UP_MANGA_CONFIG) {
            mMangaFooterConfig = it
            val item = mAdapter.getItem(binding.recyclerView.findCenterViewPosition())
            upInfoBar(item)
        }
    }

    private fun initRecyclerView() {
        val mangaColorFilter =
            GSON.fromJsonObject<MangaColorFilterConfig>(AppConfig.mangaColorFilter).getOrNull()
                ?: MangaColorFilterConfig()
        mAdapter.run {
            setMangaImageColorFilter(mangaColorFilter)
            if (AppConfig.enableMangaEInk) {
                enableMangaEInk(true, AppConfig.mangaEInkThreshold)
            } else {
                enableGray(AppConfig.enableMangaGray)
            }
        }
        setHorizontalScroll(ReadManga.enableMangaHorizontalScroll)
        binding.recyclerView.run {
            centerTabletContent(760)
            adapter = mAdapter
            itemAnimator = null
            layoutManager = mLayoutManager
            setHasFixedSize(true)
            setDisableClickScroll(ReadManga.disableClickScroll)
            setDisableMangaScale(ReadManga.disableMangaScale)
            setRecyclerViewPreloader(AppConfig.mangaPreDownloadNum)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    mAdapter.scrolling = newState != RecyclerView.SCROLL_STATE_IDLE
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        for (i in 0 until recyclerView.childCount) {
                            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i))
                            (holder as? io.legado.app.ui.book.manga.recyclerview.MangaVH<*>)?.resumeDeferredEnhancement()
                        }
                        schedulePageEnhancement()
                    }
                }
            })
            setPreScrollListener { _, dx, dy, position ->
                if (!loadingViewVisible && (dx != 0 || dy != 0 || reportedPage == null)) {
                    updateVisiblePage(position)
                }
            }
        }
        binding.webtoonFrame.run {
            onTouchMiddle {
                showReadingMenu()
            }
            onNextPage {
                scrollToNext()
            }
            onPrevPage {
                scrollToPrev()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        viewModel.initData(intent)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        justInitData = true
        viewModel.initData(intent) { justInitData = false }
    }

    override fun upContent() {
        lifecycleScope.launch {
            setTitle(ReadManga.book?.name)
            setDisableClickScroll(ReadManga.disableClickScroll)
            if (binding.recyclerView.disableMangaScale != ReadManga.disableMangaScale) {
                setDisableMangaScale(ReadManga.disableMangaScale)
            }
            if (mAdapter.isHorizontal != ReadManga.enableMangaHorizontalScroll) {
                setHorizontalScroll(ReadManga.enableMangaHorizontalScroll)
            }
            mMenu?.let(::upMenu)
            val data = ReadManga.mangaContents
            val pos = data.pos
            val list = data.items
            val curFinish = data.curFinish
            val nextFinish = data.nextFinish
            mAdapter.submitList(list) {
                if (loadingViewVisible && curFinish) {
                    binding.infobar.isVisible = true
                    updatePageIndicator(list.getOrNull(pos) as? MangaPage)
                    mLayoutManager.scrollToPositionWithOffset(pos, 0)
                    binding.flLoading.isGone = true
                    loadMoreView.visible()
                }

                if (curFinish) {
                    if (!ReadManga.hasNextChapter) {
                        loadMoreView.noMore("暂无章节了！")
                    } else if (nextFinish) {
                        loadMoreView.stopLoad()
                    } else {
                        loadMoreView.startLoad()
                    }
                }
                schedulePageEnhancement()
            }
        }
    }

    private fun updateVisiblePage(centerPosition: Int) {
        val centered = mAdapter.getItem(centerPosition)
        val page = if (mAdapter.isHorizontal) {
            centered as? MangaPage
        } else {
            val first = mLayoutManager.findFirstVisibleItemPosition()
            val last = mLayoutManager.findLastVisibleItemPosition()
            (first.coerceAtLeast(0)..last).firstNotNullOfOrNull { mAdapter.getItem(it) as? MangaPage }
        }
        if (page == null) {
            // A volume marker has no image. It may still lead into an adjacent chapter.
            val volume = centered as? ReaderLoading ?: return
            if (volume.isVolume) moveToVisibleChapter(volume.chapterIndex, 0)
            return
        }
        if (page.chapterIndex != ReadManga.durChapterIndex) {
            if (!moveToVisibleChapter(page.chapterIndex, page.index)) return
        } else if (ReadManga.durChapterPos != page.index) {
            ReadManga.durChapterPos = page.index
            ReadManga.curPageChanged()
        }
        if (reportedPage != page) updatePageIndicator(page)
    }

    private fun moveToVisibleChapter(chapter: Int, page: Int): Boolean =
        when (chapter - ReadManga.durChapterIndex) {
            1 -> ReadManga.moveToNextChapter(pageIndex = page)
            -1 -> ReadManga.moveToPrevChapter(pageIndex = page)
            else -> false
        }

    private fun updatePageIndicator(page: MangaPage?) {
        reportedPage = page
        binding.mangaMenu.upSeekBar(page?.index ?: 0, page?.imageCount ?: 0)
        if (page == null) binding.infobar.update("") else upInfoBar(page)
        schedulePageEnhancement()
    }

    private fun schedulePageEnhancement() {
        if (!readerResumed || loadingViewVisible || !ReadManga.superResolutionEnabled ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.N
        ) return
        val page = reportedPage ?: return
        val book = ReadManga.book ?: return
        val pages = mAdapter.getItems()
        val position = pages.indexOf(page)
        if (position < 0) return
        val images = pages.asSequence().drop(position + 1).filterIsInstance<MangaPage>()
            .take(5).map { it.mImageUrl }.distinct().toList()
        val window = EnhancementWindow(book.bookUrl, book.origin, images)
        if (enhancementWindow == window) return
        val previous = enhancementWindow
        val sameBook = previous?.bookUrl == window.bookUrl && previous.origin == window.origin
        if (!sameBook) stopPageEnhancement()
        enhancementWindow = window
        attemptedPrefetch.retainAll(images.toSet())
        // Keep useful work when the reader advances one page. Cancel on a distant seek.
        val active = activePrefetchUrl
        if (enhancementJob?.isActive == true &&
            (active == null || active == page.mImageUrl || active in images)) return
        enhancementJob?.cancel()
        activePrefetchUrl = null
        if (images.isEmpty()) return
        enhancementJob = lifecycleScope.launch {
            val requests = Glide.with(this@ReadMangaActivity)
            val callbacks = Handler(Looper.getMainLooper())
            while (isActive) {
                while (MangaSuperResolution.hasVisibleRequests) delay(50)
                val nextWindow = enhancementWindow ?: break
                val url = nextWindow.images.firstOrNull { it !in attemptedPrefetch } ?: break
                activePrefetchUrl = url
                val runtime = Runtime.getRuntime()
                val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
                if (available < 96L * 1024 * 1024) break
                val activeBook = ReadManga.book
                if (activeBook?.bookUrl != nextWindow.bookUrl || activeBook.origin != nextWindow.origin ||
                    !ReadManga.superResolutionEnabled
                ) break
                val target = object : CustomTarget<Drawable>() {
                    var done: (() -> Unit)? = null

                    override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                        done?.invoke()
                    }

                    override fun onLoadFailed(errorDrawable: Drawable?) {
                        done?.invoke()
                    }

                    override fun onLoadCleared(placeholder: Drawable?) = Unit
                }
                try {
                    withTimeoutOrNull(45_000L) {
                        val cancelled = { !isActive }
                        suspendCancellableCoroutine<Unit> { continuation ->
                            target.done = {
                                // Glide requires clear() to run outside its target callback.
                                callbacks.post { if (continuation.isActive) continuation.resume(Unit) }
                            }
                            BookCover.loadManga(this@ReadMangaActivity, url, sourceOrigin = nextWindow.origin,
                                prefetchCancelled = cancelled).into(target)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    AppLog.put("漫画预超分失败", error)
                } finally {
                    target.done = null
                    requests.clear(target)
                }
                if (url in enhancementWindow?.images.orEmpty()) attemptedPrefetch.add(url)
                activePrefetchUrl = null
            }
        }
    }

    private fun stopPageEnhancement() {
        enhancementJob?.cancel()
        enhancementJob = null
        activePrefetchUrl = null
        attemptedPrefetch.clear()
        enhancementWindow = null
    }

    private fun upInfoBar(page: Any?) {
        if (page !is MangaPage) {
            return
        }
        val chapterIndex = page.chapterIndex
        val chapterSize = page.chapterSize
        val chapterPos = page.index
        val imageCount = page.imageCount
        val chapterName = page.mChapterName
        mMangaFooterConfig.run {
            mLabelBuilder.clear()
            binding.infobar.isGone = hideFooter
            binding.infobar.textInfoAlignment = footerOrientation

            if (!hideChapterName) {
                mLabelBuilder.append(chapterName).append(" ")
            }

            if (!hidePageNumber) {
                if (!hidePageNumberLabel) {
                    mLabelBuilder.append(getString(R.string.manga_check_page_number))
                }
                mLabelBuilder.append("${chapterPos + 1}/${imageCount}").append(" ")
            }

            if (!hideChapter) {
                if (!hideChapterLabel) {
                    mLabelBuilder.append(getString(R.string.manga_check_chapter))
                }
                mLabelBuilder.append("${chapterIndex + 1}/${chapterSize}").append(" ")
            }

            if (!hideProgressRatio) {
                if (!hideProgressRatioLabel) {
                    mLabelBuilder.append(getString(R.string.manga_check_progress))
                }
                val percent = if (chapterSize == 0 || imageCount == 0 && chapterIndex == 0) {
                    "0.0%"
                } else if (imageCount == 0) {
                    df.format((chapterIndex + 1.0f) / chapterSize.toDouble())
                } else {
                    var percent =
                        df.format(
                            chapterIndex * 1.0f / chapterSize + 1.0f /
                                    chapterSize * (chapterPos + 1) / imageCount.toDouble()
                        )
                    if (percent == "100.0%" && (chapterIndex + 1 != chapterSize || chapterPos + 1 != imageCount)) {
                        percent = "99.9%"
                    }
                    percent
                }
                mLabelBuilder.append(percent)
            }
        }
        binding.infobar.update(
            if (mLabelBuilder.isEmpty()) "" else mLabelBuilder.toString()
        )
    }

    override fun onResume() {
        super.onResume()
        readerResumed = true
        schedulePageEnhancement()
        networkChangedListener.onNetworkChanged = {
            runOnUiThread {
                if (readerResumed && AppConfig.syncBookProgressPlus && NetworkUtils.isAvailable() &&
                    !justInitData && ReadManga.inBookshelf && ReadManga.mCallback === this) {
                    ReadManga.syncProgress()
                }
            }
        }
        networkChangedListener.register()
        if (enableAutoScrollPage) {
            mScrollTimer.isEnabledPage = true
        }
        if (enableAutoScroll) {
            mScrollTimer.isEnabled = true
        }
    }

    override fun onPause() {
        readerResumed = false
        stopPageEnhancement()
        super.onPause()
        if (ReadManga.mCallback === this) {
            if (ReadManga.inBookshelf) {
                ReadManga.saveRead(syncOnPause = !BuildConfig.DEBUG)
            }
            ReadManga.cancelPreDownloadTask()
        }
        if (!BuildConfig.DEBUG) {
            Backup.autoBack(this)
        }
        networkChangedListener.unRegister()
        mScrollTimer.isEnabledPage = false
        mScrollTimer.isEnabled = false
    }

    override fun loadFail(msg: String, retry: Boolean) {
        lifecycleScope.launch {
            if (loadingViewVisible) {
                binding.llLoading.isGone = true
                binding.llRetry.isVisible = true
                binding.tvRetry.isVisible = retry
                binding.tvMsg.text = msg
            } else {
                loadMoreView.error(null, "加载失败，点击重试")
            }
        }
    }

    override fun onDestroy() {
        progressDialog?.dismiss()
        ReadManga.unregister(this)
        mRecyclerViewPreloader?.let { binding.recyclerView.removeOnScrollListener(it) }
        binding.recyclerView.adapter = null
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        stopPageEnhancement()
        Glide.get(this).clearMemory()
    }

    override fun confirmProgress(current: BookProgress, remote: BookProgress, jump: () -> Unit) {
        val book = ReadManga.book ?: return
        if (isFinishing || isDestroyed || !readerResumed) return
        val offer = book.bookUrl to remote
        if (offeredProgress == offer) return
        offeredProgress = offer
        progressDialog?.dismiss()
        fun label(progress: BookProgress): String {
            val title = book.cbzChapterDisplayTitle(progress.durChapterTitle)?.takeIf { it.isNotBlank() }
                ?: getString(R.string.sync_chapter_number, progress.durChapterIndex + 1)
            return getString(R.string.sync_chapter_page, title, progress.durChapterPos + 1)
        }
        val watchedTime = DateUtils.formatDateTime(this, remote.durChapterTime,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
        val message = buildSpannedString {
            append(getString(R.string.sync_manga_last_watched, watchedTime))
            append("\n")
            bold { scale(1.12f) { append(label(remote)) } }
            append("\n\n")
            append(getString(R.string.sync_manga_current, label(current)))
        }
        progressDialog = AlertDialog.Builder(this)
            .setTitle(R.string.sync_manga_resume_title)
            .setMessage(message)
            .setNegativeButton(R.string.sync_manga_stay, null)
            .setPositiveButton(R.string.sync_manga_jump) { _, _ -> jump() }
            .show()
    }

    override fun showLoading() {
        lifecycleScope.launch {
            stopPageEnhancement()
            binding.flLoading.isVisible = true
        }
    }

    override fun startLoad() {
        lifecycleScope.launch {
            loadMoreView.startLoad()
        }
    }

    override fun scrollBy(distance: Int) {
        if (!binding.recyclerView.canScroll(1)) {
            return
        }
        val time = ceil(16f / distance * 10000).toInt()
        binding.recyclerView.smoothScrollBy(10000, 10000, mLinearInterpolator, time)
    }

    override fun scrollPage() {
        scrollToNext()
    }

    override val oldBook: Book?
        get() = ReadManga.book

    override fun changeTo(source: BookSource, book: Book, toc: List<BookChapter>) {
        if (book.isImage) {
            binding.flLoading.isVisible = true
            viewModel.changeTo(book, toc)
        } else {
            toastOnUi("所选择的源不是漫画源")
        }
    }

    override fun updateColorFilter(config: MangaColorFilterConfig) {
        mAdapter.setMangaImageColorFilter(config)
        updateWindowBrightness(config.l)
    }

    private fun applySuperResolution(enabled: Boolean, item: MenuItem) {
        ReadManga.superResolutionEnabled = enabled
        item.isChecked = ReadManga.superResolutionEnabled
        stopPageEnhancement()
        mAdapter.refreshSuperResolution()
        if (item.isChecked) schedulePageEnhancement()
    }

    @SuppressLint("StringFormatMatches")
    override fun onCompatCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.book_manga, menu)
        upMenu(menu)
        return super.onCompatCreateOptionsMenu(menu)
    }

    /**
     * 菜单
     */
    @SuppressLint("StringFormatMatches", "NotifyDataSetChanged")
    override fun onCompatOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.menu_manga_super_resolution -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
                applySuperResolution(!ReadManga.superResolutionEnabled, item)
            }

            R.id.menu_manga_enhancement_scope -> {
                val scope = ReadManga.book?.readConfig?.mangaEnhancementScope ?: 2
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(R.string.manga_enhancement_scope)
                    .setSingleChoiceItems(R.array.manga_enhancement_scopes, scope) { dialog, which ->
                        dialog.dismiss()
                        if (which != scope) {
                            ReadManga.updatePageSettings { mangaEnhancementScope = which }
                            if (ReadManga.superResolutionEnabled) {
                                stopPageEnhancement()
                                mAdapter.refreshSuperResolution()
                                schedulePageEnhancement()
                            }
                        }
                    }.show()
            }

            R.id.menu_change_source -> openChangeSource()

            R.id.menu_catalog -> {
                ReadManga.book?.let {
                    tocActivity.launch(it.bookUrl)
                }
            }

            R.id.menu_refresh -> {
                binding.flLoading.isVisible = true
                ReadManga.book?.let {
                    viewModel.refreshContentDur(it)
                }
            }

            R.id.menu_pre_manga_number -> {
                showNumberPickerDialog(
                    0,
                    getString(R.string.pre_download),
                    AppConfig.mangaPreDownloadNum,
                    max = 3
                ) {
                    AppConfig.mangaPreDownloadNum = it
                    item.title = getString(R.string.pre_download_m, it)
                    setRecyclerViewPreloader(it)
                }
            }

            R.id.menu_disable_manga_scale -> {
                item.isChecked = !item.isChecked
                ReadManga.updatePageSettings { disableMangaScale = item.isChecked }
                setDisableMangaScale(item.isChecked)
            }

            R.id.menu_disable_click_scroll -> {
                item.isChecked = !item.isChecked
                ReadManga.updatePageSettings { disableClickScroll = item.isChecked }
                setDisableClickScroll(item.isChecked)
            }

            R.id.menu_enable_auto_page -> {
                item.isChecked = !item.isChecked
                val menuMangaAutoPageSpeed = mMenu?.findItem(R.id.menu_manga_auto_page_speed)
                mScrollTimer.isEnabledPage = item.isChecked
                menuMangaAutoPageSpeed?.isVisible = item.isChecked
                enableAutoScrollPage = item.isChecked
                enableAutoScroll = false
                mScrollTimer.isEnabled = false
                mMenu?.findItem(R.id.menu_enable_auto_scroll)?.isChecked = false
            }

            R.id.menu_manga_auto_page_speed -> {
                showNumberPickerDialog(
                    1, getString(R.string.setting_manga_auto_page_speed),
                    AppConfig.mangaAutoPageSpeed
                ) {
                    AppConfig.mangaAutoPageSpeed = it
                    item.title = getString(R.string.manga_auto_page_speed, it)
                    mScrollTimer.setSpeed(it)
                    if (enableAutoScrollPage) {
                        mScrollTimer.isEnabledPage = true
                    }
                }
            }

            R.id.menu_manga_footer_config -> {
                showDialogFragment(MangaFooterSettingDialog())
            }

            R.id.menu_enable_horizontal_scroll -> {
                item.isChecked = !item.isChecked
                ReadManga.updatePageSettings { enableMangaHorizontalScroll = item.isChecked }
                mMenu?.findItem(R.id.menu_disable_horizontal_page_snap)?.isVisible = item.isChecked
                setHorizontalScroll(item.isChecked)
                mAdapter.notifyDataSetChanged()
            }

            R.id.menu_manga_color_filter -> {
                binding.mangaMenu.runMenuOut()
                showDialogFragment(MangaColorFilterDialog())
            }

            R.id.menu_enable_auto_scroll -> {
                item.isChecked = !item.isChecked
                mScrollTimer.isEnabled = item.isChecked
                mMenu?.findItem(R.id.menu_enable_auto_page)?.isChecked = false
                enableAutoScroll = item.isChecked
                enableAutoScrollPage = false
                mScrollTimer.isEnabledPage = false
                mMenu?.findItem(R.id.menu_manga_auto_page_speed)?.isVisible = item.isChecked
                if (enableAutoScroll) {
                    mPagerSnapHelper.attachToRecyclerView(null)
                } else if (ReadManga.enableMangaHorizontalScroll) {
                    mPagerSnapHelper.attachToRecyclerView(binding.recyclerView)
                }
            }

            R.id.menu_hide_manga_title -> {
                item.isChecked = !item.isChecked
                ReadManga.updatePageSettings { hideMangaTitle = item.isChecked }
                ReadManga.loadContent()
            }

            R.id.menu_epaper_manga -> {
                item.isChecked = !item.isChecked
                AppConfig.enableMangaEInk = item.isChecked
                mMenu?.findItem(R.id.menu_gray_manga)?.isChecked = false
                AppConfig.enableMangaGray = false
                mMenu?.findItem(R.id.menu_epaper_manga_setting)?.isVisible = item.isChecked
                mAdapter.enableMangaEInk(item.isChecked, AppConfig.mangaEInkThreshold)
            }

            R.id.menu_epaper_manga_setting -> {
                showDialogFragment(MangaEpaperDialog())
            }

            R.id.menu_disable_horizontal_page_snap -> {
                item.isChecked = !item.isChecked
                ReadManga.updatePageSettings { disableHorizontalPageSnap = item.isChecked }
                if (item.isChecked) {
                    mPagerSnapHelper.attachToRecyclerView(null)
                } else {
                    mPagerSnapHelper.attachToRecyclerView(binding.recyclerView)
                }
            }

            R.id.menu_disable_manga_page_anim -> {
                item.isChecked = !item.isChecked
                mMenu?.findItem(R.id.menu_disable_horizontal_page_snap)?.isVisible = !item.isChecked
                ReadManga.updatePageSettings { disableMangaPageAnim = item.isChecked }
                if (item.isChecked) {
                    mPagerSnapHelper.attachToRecyclerView(null)
                } else {
                    if (ReadManga.enableMangaHorizontalScroll && !ReadManga.disableHorizontalPageSnap) {
                        mPagerSnapHelper.attachToRecyclerView(binding.recyclerView)
                    }
                }
            }

            R.id.menu_gray_manga -> {
                item.isChecked = !item.isChecked
                AppConfig.enableMangaGray = item.isChecked
                mMenu?.findItem(R.id.menu_epaper_manga)?.isChecked = false
                AppConfig.enableMangaEInk = false
                mMenu?.findItem(R.id.menu_epaper_manga_setting)?.isVisible = false
                mAdapter.enableGray(item.isChecked)
            }
        }
        return super.onCompatOptionsItemSelected(item)
    }

    override fun openBookInfoActivity() {
        ReadManga.book?.let {
            bookInfoActivity.launch {
                putExtra("name", it.name)
                putExtra("author", it.author)
            }
        }
    }

    override fun upSystemUiVisibility(menuIsVisible: Boolean) {
        toggleSystemBar(menuIsVisible)
        if (enableAutoScroll) {
            mScrollTimer.isEnabled = !menuIsVisible
        }
        if (enableAutoScrollPage) {
            mScrollTimer.isEnabledPage = !menuIsVisible
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action
        val isDown = action == 0

        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (isDown && !binding.mangaMenu.canShowMenu) {
                binding.mangaMenu.runMenuIn()
                return true
            }
            if (!isDown && !binding.mangaMenu.canShowMenu) {
                binding.mangaMenu.canShowMenu = true
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun setRecyclerViewPreloader(maxPreload: Int) {
        if (mRecyclerViewPreloader != null) {
            binding.recyclerView.removeOnScrollListener(mRecyclerViewPreloader!!)
        }
        mRecyclerViewPreloader = RecyclerViewPreloader(
            Glide.with(this), mAdapter, mSizeProvider, maxPreload.coerceIn(0, 3)
        )
        binding.recyclerView.addOnScrollListener(mRecyclerViewPreloader!!)
    }

    private fun setHorizontalScroll(enable: Boolean) {
        mAdapter.isHorizontal = enable
        if (enable) {
            if (!enableAutoScroll) {
                if (ReadManga.disableHorizontalPageSnap || ReadManga.disableMangaPageAnim) {
                    mPagerSnapHelper.attachToRecyclerView(null)
                } else {
                    mPagerSnapHelper.attachToRecyclerView(binding.recyclerView)
                }
            }
            mLayoutManager.orientation = LinearLayoutManager.HORIZONTAL
        } else {
            mPagerSnapHelper.attachToRecyclerView(null)
            mLayoutManager.orientation = LinearLayoutManager.VERTICAL
        }
    }

    @SuppressLint("StringFormatMatches")
    private fun upMenu(menu: Menu) {
        this.mMenu = menu
        menu.findItem(R.id.menu_manga_super_resolution).apply {
            isEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
            isChecked = isEnabled && ReadManga.superResolutionEnabled
            if (!isEnabled) setTitle(R.string.manga_super_resolution_unsupported)
        }
        menu.findItem(R.id.menu_manga_enhancement_scope).isEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
        menu.findItem(R.id.menu_pre_manga_number).title =
            getString(R.string.pre_download_m, AppConfig.mangaPreDownloadNum)
        menu.findItem(R.id.menu_disable_manga_scale).isChecked = ReadManga.disableMangaScale
        menu.findItem(R.id.menu_disable_click_scroll).isChecked = ReadManga.disableClickScroll
        menu.findItem(R.id.menu_manga_auto_page_speed).title =
            getString(R.string.manga_auto_page_speed, AppConfig.mangaAutoPageSpeed)
        menu.findItem(R.id.menu_enable_horizontal_scroll).isChecked =
            ReadManga.enableMangaHorizontalScroll
        menu.findItem(R.id.menu_epaper_manga).isChecked = AppConfig.enableMangaEInk
        menu.findItem(R.id.menu_epaper_manga_setting).isVisible = AppConfig.enableMangaEInk
        menu.findItem(R.id.menu_disable_horizontal_page_snap).run {
            isVisible = ReadManga.enableMangaHorizontalScroll && !ReadManga.disableMangaPageAnim
            isChecked = ReadManga.disableHorizontalPageSnap || ReadManga.disableMangaPageAnim
        }
        menu.findItem(R.id.menu_disable_manga_page_anim).isChecked = ReadManga.disableMangaPageAnim
        menu.findItem(R.id.menu_gray_manga).isChecked = AppConfig.enableMangaGray
    }

    private fun setDisableMangaScale(disable: Boolean) {
        binding.webtoonFrame.disableMangaScale = disable
        binding.recyclerView.disableMangaScale = disable
        if (disable) {
            binding.recyclerView.resetZoom()
        }
    }

    private fun setDisableClickScroll(disable: Boolean) {
        binding.webtoonFrame.disabledClickScroll = disable
    }

    private fun upLayoutInDisplayCutoutMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun scrollToNext() {
        scrollPageTo(1)
    }

    private fun scrollToPrev() {
        scrollPageTo(-1)
    }

    private fun scrollPageTo(direction: Int) {
        if (!binding.recyclerView.canScroll(direction)) {
            return
        }
        var dx = 0
        var dy = 0
        if (ReadManga.enableMangaHorizontalScroll) {
            dx = binding.recyclerView.run {
                width - paddingStart - paddingEnd
            }
        } else {
            dy = binding.recyclerView.run {
                height - paddingTop - paddingBottom
            }
        }
        dx *= direction
        dy *= direction
        if (ReadManga.disableMangaPageAnim) {
            binding.recyclerView.scrollBy(dx, dy)
        } else {
            binding.recyclerView.smoothScrollBy(dx, dy)
        }
    }

    private fun showNumberPickerDialog(
        min: Int,
        title: String,
        initValue: Int,
        max: Int = 9999,
        callback: (Int) -> Unit,
    ) {
        NumberPickerDialog(this)
            .setTitle(title)
            .setMaxValue(max)
            .setMinValue(min)
            .setValue(initValue)
            .show {
                callback.invoke(it)
            }
    }

    override fun finish() {
        val book = ReadManga.book ?: return super.finish()

        if (ReadManga.inBookshelf) {
            return super.finish()
        }

        if (!AppConfig.showAddToShelfAlert) {
            viewModel.removeFromBookshelf { super.finish() }
        } else {
            alert(title = getString(R.string.add_to_bookshelf)) {
                setMessage(getString(R.string.check_add_bookshelf, book.name))
                okButton {
                    ReadManga.book?.removeType(BookType.notShelf)
                    ReadManga.book?.save()
                    ReadManga.inBookshelf = true
                    setResult(RESULT_OK)
                }
                noButton { viewModel.removeFromBookshelf { super.finish() } }
            }
        }
    }

    fun updateWindowBrightness(brightness: Int) {
        val layoutParams = window.attributes
        val normalizedBrightness = brightness.toFloat() / 255.0f
        layoutParams.screenBrightness = normalizedBrightness.coerceIn(0f, 1f)
        window.attributes = layoutParams
        // 强制刷新屏幕
        window.decorView.postInvalidate()
    }

    override fun skipToPage(index: Int) {
        val durChapterIndex = ReadManga.durChapterIndex
        val itemPos = mAdapter.getItems().fastBinarySearch {
            val chapterIndex: Int
            val pageIndex: Int
            if (it is BaseMangaPage) {
                chapterIndex = it.chapterIndex
                pageIndex = it.index
            } else {
                error("unknown item type")
            }
            val delta = chapterIndex - durChapterIndex
            if (delta != 0) {
                delta
            } else {
                pageIndex - index
            }
        }
        if (itemPos > -1) {
            mLayoutManager.scrollToPositionWithOffset(itemPos, 0)
            updatePageIndicator(mAdapter.getItem(itemPos) as? MangaPage)
            ReadManga.durChapterPos = index
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                scrollToPrev()
                return true
            }

            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                scrollToNext()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun updateEepaper(value: Int) {
        mAdapter.updateThreshold(value)
    }
}
