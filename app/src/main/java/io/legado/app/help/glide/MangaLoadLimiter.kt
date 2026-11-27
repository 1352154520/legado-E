package io.legado.app.help.glide

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Background loads share one slot, leaving capacity for visible pages. */
internal class MangaLoadLimiter {
    private val loads = Semaphore(2)
    private val preloads = Semaphore(1)

    suspend fun <T> withLoad(background: Boolean, block: suspend () -> T): T =
        if (background) {
            preloads.withPermit { loads.withPermit { block() } }
        } else {
            loads.withPermit { block() }
        }
}
