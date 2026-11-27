package io.legado.app.help.glide

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Test

class MangaLoadLimiterTest {
    @Test fun queuedPreloadsLeaveRoomForVisiblePage() = runBlocking {
        withTimeout(5_000) {
            val limiter = MangaLoadLimiter()
            val release = CompletableDeferred<Unit>()
            val backgroundStarted = CompletableDeferred<Unit>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                limiter.withLoad(true) {
                    backgroundStarted.complete(Unit)
                    release.await()
                }
            }
            backgroundStarted.await()
            val secondStarted = CompletableDeferred<Unit>()
            val second = launch(start = CoroutineStart.UNDISPATCHED) {
                limiter.withLoad(true) { secondStarted.complete(Unit) }
            }
            val visibleStarted = CompletableDeferred<Unit>()
            val visible = launch(start = CoroutineStart.UNDISPATCHED) {
                limiter.withLoad(false) {
                    visibleStarted.complete(Unit)
                    release.await()
                }
            }
            visibleStarted.await()
            assertFalse(secondStarted.isCompleted)
            release.complete(Unit)
            first.join()
            visible.join()
            second.join()
        }
    }

    @Test fun cancellingBackgroundWaiterReleasesCapacity() = runBlocking {
        withTimeout(5_000) {
            val limiter = MangaLoadLimiter()
            val release = CompletableDeferred<Unit>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                limiter.withLoad(true) { release.await() }
            }
            val waiting = launch(start = CoroutineStart.UNDISPATCHED) { limiter.withLoad(true) {} }
            waiting.cancelAndJoin()
            first.cancelAndJoin()
            limiter.withLoad(true) {}
            limiter.withLoad(false) {}
        }
    }
}
