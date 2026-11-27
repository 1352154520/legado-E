package io.legado.app.help.glide

import android.net.Uri
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.signature.ObjectKey
import io.legado.app.data.appDb
import io.legado.app.help.book.isCbz
import io.legado.app.help.book.isEpub
import io.legado.app.model.localBook.ComicFile
import io.legado.app.model.localBook.EpubFile
import java.io.InputStream

/** Stream the visible archive image directly to Glide; never preload the entire book. */
class LocalMangaImageLoader : ModelLoader<Uri, InputStream> {
    override fun handles(model: Uri) = model.scheme == "legado-manga"

    override fun buildLoadData(model: Uri, width: Int, height: Int, options: Options) =
        ModelLoader.LoadData(ObjectKey(model), object : DataFetcher<InputStream> {
            private var stream: InputStream? = null
            @Volatile private var cancelled = false
            override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
                try {
                    val bookUrl = requireNotNull(model.getQueryParameter("book"))
                    val src = requireNotNull(model.getQueryParameter("src"))
                    val book = appDb.bookDao.getBook(bookUrl) ?: error("本地漫画已移出书架")
                    val input = when {
                        book.isCbz -> ComicFile.getImage(book, src)
                        book.isEpub -> EpubFile.getImage(book, src)
                        else -> null
                    } ?: error("无法读取本地漫画图片: $src")
                    stream = input
                    if (cancelled) input.close() else callback.onDataReady(input)
                } catch (e: Exception) {
                    if (!cancelled) callback.onLoadFailed(e)
                }
            }
            override fun cleanup() { runCatching { stream?.close() }; stream = null }
            override fun cancel() { cancelled = true }
            override fun getDataClass() = InputStream::class.java
            override fun getDataSource() = DataSource.LOCAL
        })

    class Factory : ModelLoaderFactory<Uri, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory) = LocalMangaImageLoader()
        override fun teardown() = Unit
    }
}
