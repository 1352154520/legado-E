package io.legado.app.help.book

import io.legado.app.constant.AppPattern

/** Completion requires readable chapter content and every referenced image. */
internal object OfflineImageStatus {
    fun canReuseContent(content: String?, requireImages: Boolean): Boolean =
        !content.isNullOrBlank() && (!requireImages || AppPattern.imgPattern.matcher(content).find())

    fun isComplete(
        content: String?,
        requireImages: Boolean,
        resolve: (String) -> String,
        isValid: (String) -> Boolean
    ): Boolean {
        val text = content ?: return false
        if (!canReuseContent(text, requireImages)) return false
        val matcher = AppPattern.imgPattern.matcher(text)
        var count = 0
        while (matcher.find()) {
            count++
            if (!isValid(resolve(matcher.group(1)!!))) return false
        }
        return !requireImages || count > 0
    }
}
