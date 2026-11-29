package io.legado.app.help.book

import io.legado.app.data.dao.ProgressChapter
import io.legado.app.data.entities.BookProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgressChapterMatcherTest {
    @Test fun furtherChapterThenFurtherPageWinsRegardlessOfTime() {
        val ahead = BookProgress("书", "作者", 99, 2, 1000, "第100话")
        val reread = ahead.copy(durChapterIndex = 19, durChapterPos = 40, durChapterTime = 2000)
        assertTrue(ahead.isFurtherThan(reread))
        assertFalse(reread.isFurtherThan(ahead))
        assertTrue(ahead.copy(durChapterPos = 3).isFurtherThan(ahead))
        assertFalse(ahead.copy(durChapterTime = 3000).isFurtherThan(ahead))
    }

    @Test fun matchesBothDirectionsAcrossExtraFrontMatter() {
        val cbz = ProgressChapter(15, "13 就是你！叛徒！ · 共80页（全书753–832 页）")
        val online = ProgressChapter(12, "第13话 就是你！叛徒！")
        assertEquals(cbz, ProgressChapterMatcher.find(online.title, listOf(cbz)))
        assertEquals(online, ProgressChapterMatcher.find(cbz.title, listOf(online)))
    }

    @Test fun ambiguousEpisodeRequiresMatchingSubtitle() {
        val first = ProgressChapter(9, "第13话 上")
        val second = ProgressChapter(10, "第13话 下")
        val toc = listOf(first, second)
        assertNull(ProgressChapterMatcher.find("13", toc))
        assertEquals(second, ProgressChapterMatcher.find("13 下", toc))
        assertNull(ProgressChapterMatcher.find("第99话", toc))
    }
}
