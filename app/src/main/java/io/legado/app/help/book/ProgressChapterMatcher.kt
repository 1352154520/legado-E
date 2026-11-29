package io.legado.app.help.book

import io.legado.app.data.dao.ProgressChapter
import io.legado.app.utils.StringUtils
import java.text.Normalizer

object ProgressChapterMatcher {
    private val pageSuffix = Regex("""\s*·\s*共\s*\d+\s*页\s*\(全书.*?页\)$""")
    private val episode = Regex("""^(?:第\s*([\d〇零一二两三四五六七八九十百千万]+)\s*[话章回集]|(\d+)(?=\s|$))\s*[:、.\-]?\s*(.*)$""")
    private val spaces = Regex("""\s+""")

    private fun clean(title: String) = Normalizer.normalize(title, Normalizer.Form.NFKC)
        .trim().replace(pageSuffix, "").trim()

    private fun number(title: String): Int? = episode.matchEntire(title)?.let {
        val token = it.groupValues[1].ifEmpty { it.groupValues[2] }
        token.toIntOrNull() ?: StringUtils.stringToInt(token).takeIf { n -> n >= 0 }
    }

    fun find(title: String, chapters: List<ProgressChapter>): ProgressChapter? {
        val wanted = clean(title)
        if (wanted.isEmpty()) return null
        val key = wanted.replace(spaces, "")
        val exact = chapters.filter { clean(it.title).replace(spaces, "") == key }
        if (exact.isNotEmpty()) return exact.singleOrNull()
        val n = number(wanted) ?: return null
        val candidates = chapters.filter { number(clean(it.title)) == n }
        if (candidates.size == 1) return candidates.single()
        val label = episode.matchEntire(wanted)?.groupValues?.get(3)?.replace(spaces, "")
        if (label.isNullOrEmpty()) return null
        return candidates.singleOrNull {
            episode.matchEntire(clean(it.title))?.groupValues?.get(3)?.replace(spaces, "") == label
        }
    }
}
