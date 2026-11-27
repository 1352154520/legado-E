package io.legado.app.help.book

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

class OfflineImageStatusTest {
    private val base = URI("https://example.com/comic/chapter.html")
    private val images = "<img src=\"../images/1.jpg\"><img src=\"//cdn.example.com/2.jpg\">"
    private fun complete(content: String?, valid: Set<String>, comic: Boolean = true) =
        OfflineImageStatus.isComplete(content, comic,
            { base.resolve(it).toString() }, { it in valid })

    @Test fun linksWithoutImageFilesAreIncomplete() {
        assertFalse(complete(images, emptySet()))
    }
    @Test fun oneMissingOrInvalidImagePreventsCompletion() {
        assertFalse(complete(images, setOf("https://example.com/images/1.jpg")))
    }
    @Test fun relativeAndProtocolRelativeImagesUseResolvedCacheKeys() {
        assertTrue(complete(images, setOf("https://example.com/images/1.jpg", "https://cdn.example.com/2.jpg")))
    }
    @Test fun retryBecomesCompleteAfterMissingImageIsSaved() {
        val valid = mutableSetOf("https://example.com/images/1.jpg")
        assertFalse(complete(images, valid))
        valid.add("https://cdn.example.com/2.jpg")
        assertTrue(complete(images, valid))
    }
    @Test fun missingContentAndComicErrorPagesAreNotComplete() {
        assertFalse(complete(null, emptySet()))
        assertFalse(complete("", emptySet()))
        assertFalse(complete("下载失败，请重试", emptySet()))
    }
    @Test fun plainTextBooksDoNotRequireImages() {
        assertTrue(complete("章节正文", emptySet(), comic = false))
    }
    @Test fun invalidComicCacheMustBeFetchedAgainRatherThanRetriedForImages() {
        assertFalse(OfflineImageStatus.canReuseContent("书源失效", true))
        assertFalse(OfflineImageStatus.canReuseContent("   ", false))
        assertTrue(OfflineImageStatus.canReuseContent(images, true))
        assertTrue(OfflineImageStatus.canReuseContent("普通小说正文", false))
    }
}
