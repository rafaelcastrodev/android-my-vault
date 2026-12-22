package dev.myvault.data.video

import androidx.media3.common.PlaybackException

/**
 * Maps player failures to the two generic messages (ADR 0016). Pure, so the
 * rules are testable without a player; no detail of the cause reaches the UI
 * or the logs.
 */
object VideoErrors {
    /** Error codes that mean "this device cannot decode or parse this file". */
    private val unsupportedCodes =
        setOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        )

    /**
     * A vault read failure (crypto, storage, locked session) is always
     * [VideoFailure.UNREADABLE], whatever code Media3 attached; only the
     * decoder and container codes above mean [VideoFailure.UNSUPPORTED].
     */
    fun classify(
        errorCode: Int,
        cause: Throwable?,
    ): VideoFailure =
        when {
            cause != null && VideoPlaybackPolicy.isFatal(cause) -> VideoFailure.UNREADABLE
            errorCode in unsupportedCodes -> VideoFailure.UNSUPPORTED
            else -> VideoFailure.UNREADABLE
        }

    /**
     * ExoPlayer plays an audio-only result without an error when no video
     * track can be decoded; for a vault video that is "unsupported".
     *
     * @param videoTracks one entry per video track: whether this device supports it.
     */
    fun hasSupportedVideo(videoTracks: List<Boolean>): Boolean = videoTracks.any { it }
}
