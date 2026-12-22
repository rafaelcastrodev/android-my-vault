package dev.myvault.feature.video

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.myvault.data.video.VideoFailure
import dev.myvault.data.video.VideoPlayback
import dev.myvault.data.video.VideoRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class PlayerState<P : Any>(
    val player: P? = null,
    val loading: Boolean = true,
    val failure: VideoFailure? = null,
) {
    override fun toString(): String = "PlayerState(loading=$loading, failure=$failure)"
}

/**
 * Owns the one player of the route (ADR 0016, D4): created for the session
 * generation captured when the route opened, kept across rotation, released
 * on close, back, lock and when the entry is cleared. A failed player is
 * released at once; only an unreadable video offers a new attempt.
 */
class PlayerViewModel<P : Any>(
    private val videos: VideoPlayback<P>,
    private val video: VideoRef,
) : ViewModel() {
    private val generation = videos.generation()
    private val mutableState = MutableStateFlow(PlayerState<P>())
    val state: StateFlow<PlayerState<P>> = mutableState.asStateFlow()
    private var work: Job? = null
    private var attempt = 0
    private var closed = false

    init {
        viewModelScope.launch {
            videos.sessionStates.collect {
                if (!videos.isOpen(generation)) close()
            }
        }
        start()
    }

    private fun start() {
        if (closed || !videos.isOpen(generation)) {
            close()
            return
        }
        val current = ++attempt
        mutableState.value = PlayerState()
        work =
            viewModelScope.launch {
                val player =
                    try {
                        videos.open(video, generation) { failure -> fail(current, failure) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        fail(current, VideoFailure.UNREADABLE)
                        return@launch
                    }
                val stale = closed || current != attempt || !videos.isOpen(generation)
                if (stale || state.value.failure != null) {
                    videos.release(player)
                    return@launch
                }
                mutableState.value = PlayerState(player = player, loading = false)
            }
    }

    private fun fail(
        current: Int,
        failure: VideoFailure,
    ) {
        if (closed || current != attempt) return
        val player = state.value.player
        mutableState.value = PlayerState(loading = false, failure = failure)
        player?.let(videos::release)
    }

    /** A new player for an unreadable video; an unsupported one would fail the same way. */
    fun retry() {
        if (closed || state.value.failure != VideoFailure.UNREADABLE) return
        work?.cancel()
        work = null
        start()
    }

    /** Explicit exit (close, back, lock): releases before the navigation fade finishes. Idempotent. */
    fun close() {
        if (closed) return
        closed = true
        attempt++
        work?.cancel()
        work = null
        val player = state.value.player
        mutableState.value = PlayerState(loading = false)
        player?.let(videos::release)
    }

    val isClosed: Boolean get() = closed

    override fun onCleared() = close()
}
