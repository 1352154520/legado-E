package io.legado.app.help.glide.progress

import io.legado.app.model.analyzeRule.AnalyzeUrl

/**
 * 进度监听器管理类
 * 加入图片加载进度监听，加入Https支持
 */
object ProgressManager {
    // Registrations and notifications are dispatched on the main thread.
    private val listenersMap = mutableMapOf<String, MutableSet<OnProgressListener>>()

    val LISTENER = object : ProgressResponseBody.InternalProgressListener {
        override fun onProgress(url: String, bytesRead: Long, totalBytes: Long, complete: Boolean) {
            val listeners = listenersMap[url] ?: return
            val percentage = when {
                complete -> 100
                totalBytes > 0 -> (bytesRead * 100.0 / totalBytes).toInt().coerceIn(0, 99)
                else -> 0
            }
            listeners.toList().forEach { it(complete, percentage, bytesRead, totalBytes) }
        }
    }

    fun addListener(url: String, listener: OnProgressListener): (() -> Unit)? {
        if (url.isEmpty()) return null
        val key = getUrlNoOption(url)
        listenersMap.getOrPut(key, ::mutableSetOf).add(listener)
        return {
            listenersMap[key]?.let { listeners ->
                listeners.remove(listener)
                if (listeners.isEmpty()) listenersMap.remove(key)
            }
        }
    }

    private fun getUrlNoOption(url: String): String {
        val urlMatcher = AnalyzeUrl.paramPattern.matcher(url)
        return if (urlMatcher.find()) {
            url.take(urlMatcher.start())
        } else {
            url
        }
    }

}
