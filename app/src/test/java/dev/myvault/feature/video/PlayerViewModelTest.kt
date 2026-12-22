package dev.myvault.feature.video

import dev.myvault.data.media.SessionState
import dev.myvault.data.video.VideoFailure
import dev.myvault.data.video.VideoPlayback
import dev.myvault.data.video.VideoRef
import dev.myvault.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {
    @get:Rule val main = MainDispatcherRule(UnconfinedTestDispatcher())
    private val video = VideoRef("video")

    private class FakePlayback : VideoPlayback<String> {
        override val sessionStates = MutableStateFlow(SessionState(0, true))
        var openOverride: Boolean? = null
        val opened = mutableListOf<String>()
        val released = mutableListOf<String>()
        val generations = mutableListOf<Long>()
        var failures: ((VideoFailure) -> Unit)? = null
        var gate: CompletableDeferred<Unit>? = null
        var failure: Exception? = null
        var failImmediately: VideoFailure? = null

        override fun generation(): Long = sessionStates.value.generation

        override fun isOpen(generation: Long): Boolean =
            openOverride ?: (sessionStates.value == SessionState(generation, true))

        override suspend fun open(
            ref: VideoRef,
            generation: Long,
            onFailure: (VideoFailure) -> Unit,
        ): String {
            generations += generation
            gate?.await()
            failure?.let { throw it }
            failures = onFailure
            val player = "player-${opened.size}"
            opened += player
            failImmediately?.let(onFailure)
            return player
        }

        override fun release(player: String) {
            released += player
        }

        fun lock() {
            sessionStates.value = SessionState(sessionStates.value.generation + 1, false)
        }
    }

    @Test fun opensOnePlayerForTheCapturedGeneration() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            assertEquals("player-0", model.state.value.player)
            assertFalse(model.state.value.loading)
            assertEquals(listOf(0L), playback.generations)
            assertEquals(listOf("player-0"), playback.opened)
        }

    @Test fun closeReleasesExactlyOnce() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            model.close()
            model.close()
            assertEquals(listOf("player-0"), playback.released)
            assertNull(model.state.value.player)
            assertTrue(model.isClosed)
        }

    @Test fun lockReleasesThePlayer() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            playback.lock()
            assertEquals(listOf("player-0"), playback.released)
            assertNull(model.state.value.player)
            assertTrue(model.isClosed)
            model.retry()
            assertEquals(1, playback.opened.size)
        }

    @Test fun lockWhileOpeningCancelsBeforeAPlayerExists() =
        runTest {
            val playback = FakePlayback().apply { gate = CompletableDeferred() }
            val model = PlayerViewModel(playback, video)
            assertTrue(model.state.value.loading)
            playback.lock()
            playback.gate?.complete(Unit)
            assertTrue(playback.opened.isEmpty())
            assertTrue(playback.released.isEmpty())
            assertNull(model.state.value.player)
        }

    @Test fun aPlayerFromAnOlderGenerationIsReleasedAtOnce() =
        runTest {
            val playback = FakePlayback().apply { gate = CompletableDeferred() }
            val model = PlayerViewModel(playback, video)
            // The generation changed, but the collector has not run yet.
            playback.openOverride = false
            playback.gate?.complete(Unit)
            assertEquals(listOf("player-0"), playback.released)
            assertNull(model.state.value.player)
        }

    @Test fun lockedAtCreationNeverOpens() =
        runTest {
            val playback = FakePlayback().apply { lock() }
            val model = PlayerViewModel(playback, video)
            assertTrue(playback.opened.isEmpty())
            assertTrue(model.isClosed)
            assertFalse(model.state.value.loading)
        }

    @Test fun failureReleasesThePlayerAndRetryOpensANewOne() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            playback.failures?.invoke(VideoFailure.UNREADABLE)
            assertEquals(VideoFailure.UNREADABLE, model.state.value.failure)
            assertNull(model.state.value.player)
            assertEquals(listOf("player-0"), playback.released)
            model.retry()
            assertEquals("player-1", model.state.value.player)
            assertNull(model.state.value.failure)
            // A late callback of the released player is ignored.
            assertEquals(2, playback.opened.size)
        }

    @Test fun lateFailureOfAReleasedPlayerIsIgnored() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            val first = playback.failures
            first?.invoke(VideoFailure.UNREADABLE)
            model.retry()
            first?.invoke(VideoFailure.UNREADABLE)
            assertEquals("player-1", model.state.value.player)
            assertEquals(listOf("player-0"), playback.released)
        }

    @Test fun unsupportedVideoOffersNoRetry() =
        runTest {
            val playback = FakePlayback()
            val model = PlayerViewModel(playback, video)
            playback.failures?.invoke(VideoFailure.UNSUPPORTED)
            model.retry()
            assertEquals(VideoFailure.UNSUPPORTED, model.state.value.failure)
            assertEquals(1, playback.opened.size)
        }

    @Test fun failureDuringOpenReleasesThePlayerItReturns() =
        runTest {
            val playback = FakePlayback().apply { failImmediately = VideoFailure.UNSUPPORTED }
            val model = PlayerViewModel(playback, video)
            assertEquals(VideoFailure.UNSUPPORTED, model.state.value.failure)
            assertNull(model.state.value.player)
            assertEquals(listOf("player-0"), playback.released)
        }

    @Test fun missingItemOrOpenErrorIsUnreadable() =
        runTest {
            val playback = FakePlayback().apply { failure = IllegalStateException() }
            val model = PlayerViewModel(playback, video)
            assertEquals(VideoFailure.UNREADABLE, model.state.value.failure)
            assertTrue(playback.released.isEmpty())
            playback.failure = null
            model.retry()
            assertEquals("player-0", model.state.value.player)
        }

    @Test fun stateAndRefsHideIdentifiers() {
        assertFalse(VideoRef("secret-id").toString().contains("secret-id"))
        assertFalse(PlayerState(player = "secret-player").toString().contains("secret-player"))
    }
}
