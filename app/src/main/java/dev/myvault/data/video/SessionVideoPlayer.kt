package dev.myvault.data.video

import android.content.Context
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import dev.myvault.core.session.VaultSession
import dev.myvault.core.storage.VaultObjectStore
import dev.myvault.data.media.SessionState
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaStatus
import dev.myvault.domain.repository.MediaRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** Creates and releases players bound to one video of one session generation (ADR 0016). */
interface VideoPlayback<P : Any> {
    val sessionStates: Flow<SessionState>

    fun generation(): Long

    fun isOpen(generation: Long): Boolean

    /**
     * Resolves [ref] off the main thread, then builds a prepared player that
     * starts playing. Call from the main thread; the player belongs to it.
     * [onFailure] is called at most once, on the main thread.
     *
     * @throws Exception when the item is missing, not a ready video, or the session is closed.
     */
    @MainThread
    suspend fun open(
        ref: VideoRef,
        generation: Long,
        onFailure: (VideoFailure) -> Unit,
    ): P

    @MainThread
    fun release(player: P)
}

/**
 * Real players: ExoPlayer over [VaultDataSource], with the buffer and retry
 * rules of [VideoPlaybackPolicy]. No MediaSession, no notification, no wake
 * lock, no cache, no background playback; audio focus for a movie and pause
 * when headphones are disconnected. Media3's own logging is turned off,
 * since its messages can include URIs and format details.
 *
 * @param transferListener test hook that observes plaintext bytes read.
 * @param loadControl test hook for the buffer measurement (ADR 0016, D3); production uses the policy.
 */
@OptIn(UnstableApi::class)
class SessionVideoPlayer<H : AutoCloseable>(
    context: Context,
    private val session: VaultSession<H>,
    private val mediaOf: (H) -> MediaRepository,
    private val store: VaultObjectStore,
    private val transferListener: TransferListener? = null,
    private val loadControl: () -> LoadControl = VideoPlaybackPolicy::loadControl,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : VideoPlayback<Player> {
    private val appContext = context.applicationContext
    private val players = AtomicInteger()

    init {
        Log.setLogLevel(Log.LOG_LEVEL_OFF)
    }

    /** Players created and not yet released (instrumented tests check that exits release them). */
    val activePlayers: Int get() = players.get()

    override val sessionStates: Flow<SessionState> =
        combine(session.generations, session.isUnlocked) { generation, unlocked -> SessionState(generation, unlocked) }

    override fun generation(): Long = session.currentGeneration()

    override fun isOpen(generation: Long): Boolean =
        session.currentGeneration() == generation && session.isUnlocked.value

    override suspend fun open(
        ref: VideoRef,
        generation: Long,
        onFailure: (VideoFailure) -> Unit,
    ): Player {
        val objectName =
            withContext(dispatcher) {
                check(isOpen(generation))
                val item = checkNotNull(mediaOf(checkNotNull(session.databaseOrNull())).get(ref.id))
                check(item.kind == MediaKind.VIDEO && item.status == MediaStatus.READY)
                item.objectName
            }
        check(isOpen(generation))
        val player = build(objectName, generation)
        players.incrementAndGet()
        player.addListener(FailureListener(player, onFailure))
        player.setMediaItem(MediaItem.fromUri(VaultDataSource.URI))
        player.prepare()
        player.playWhenReady = true
        return player
    }

    override fun release(player: Player) {
        player.release()
        players.decrementAndGet()
    }

    private fun build(
        objectName: String,
        generation: Long,
    ): ExoPlayer {
        val sources = VaultDataSource.Factory(session, store, objectName, generation, transferListener)
        val mediaSources =
            ProgressiveMediaSource
                .Factory(sources, DefaultExtractorsFactory())
                .setLoadErrorHandlingPolicy(VideoLoadErrorPolicy())
        val audio =
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
        return ExoPlayer
            .Builder(appContext)
            .setMediaSourceFactory(mediaSources)
            .setLoadControl(loadControl())
            .setAudioAttributes(audio, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NONE)
            .build()
    }

    /** Maps errors, and "no supported video track" (which ExoPlayer does not report), to [VideoFailure]. */
    private class FailureListener(
        private val player: Player,
        private val onFailure: (VideoFailure) -> Unit,
    ) : Player.Listener {
        private var reported = false

        override fun onPlayerError(error: PlaybackException) {
            report(VideoErrors.classify(error.errorCode, error.cause))
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (!tracks.isEmpty) checkVideo(tracks)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) {
                checkVideo(player.currentTracks)
            }
        }

        private fun checkVideo(tracks: Tracks) {
            val video =
                tracks.groups
                    .filter { it.type == C.TRACK_TYPE_VIDEO }
                    .flatMap { group -> (0 until group.length).map { group.isTrackSupported(it, true) } }
            if (!VideoErrors.hasSupportedVideo(video)) {
                player.stop()
                report(VideoFailure.UNSUPPORTED)
            }
        }

        private fun report(failure: VideoFailure) {
            if (reported) return
            reported = true
            onFailure(failure)
        }
    }
}
