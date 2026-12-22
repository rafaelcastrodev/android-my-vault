package dev.myvault.data.video

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.storage.StorageException

/**
 * Buffering and retry rules of the player (ADR 0016, D3).
 *
 * The buffer is set explicitly for both of Media3's local and streaming
 * profiles (the opaque `vault://` scheme would otherwise select the
 * streaming defaults): a hard 32 MiB byte target, 5–30 s of media, and 1 s
 * to start or resume after a stall. The byte target wins over the minimum
 * duration, so a high-bitrate video keeps at most ~32 MiB of compressed
 * samples in the Java heap.
 */
object VideoPlaybackPolicy {
    const val TARGET_BUFFER_BYTES: Int = 32 * 1024 * 1024
    const val MIN_BUFFER_MS: Int = 5_000
    const val MAX_BUFFER_MS: Int = 30_000
    const val BUFFER_FOR_PLAYBACK_MS: Int = 1_000
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS: Int = 1_000

    @OptIn(UnstableApi::class)
    fun loadControl(): DefaultLoadControl =
        DefaultLoadControl
            .Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            ).setTargetBufferBytes(TARGET_BUFFER_BYTES)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

    /**
     * Failures that a retry cannot fix: authentication or format errors of
     * the encrypted object, a missing object, any other storage error and a
     * locked session. Looks through the cause chain, since Media3 may wrap
     * the source's exception.
     */
    fun isFatal(error: Throwable): Boolean =
        generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }
            .take(MAX_CAUSE_DEPTH)
            .any { it is VaultCryptoException || it is StorageException || it is VideoSessionClosedException }

    private const val MAX_CAUSE_DEPTH = 16
}

/** Media3's default retries, except for [VideoPlaybackPolicy.isFatal] failures, which surface at once. */
@OptIn(UnstableApi::class)
class VideoLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (VideoPlaybackPolicy.isFatal(loadErrorInfo.exception)) {
            C.TIME_UNSET
        } else {
            super.getRetryDelayMsFor(loadErrorInfo)
        }
}
