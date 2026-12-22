package dev.myvault.data.video

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.storage.StorageException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.IOException

class VideoPlaybackPolicyTest {
    @Test fun cryptoStorageAndSessionFailuresAreNeverRetried() {
        val fatal =
            listOf(
                VaultCryptoException.AuthenticationFailed(),
                VaultCryptoException.Truncated(),
                VaultCryptoException.InvalidFormat(),
                VaultCryptoException.KeyNotFound(),
                VaultCryptoException.UnsupportedVersion(9),
                StorageException.ObjectMissing(),
                StorageException.Io(),
                VideoSessionClosedException(),
            )
        fatal.forEach { assertTrue(it.toString(), VideoPlaybackPolicy.isFatal(it)) }
    }

    @Test fun wrappedFatalFailuresAreFoundInTheCauseChain() {
        val wrapped = IOException(IllegalStateException(VaultCryptoException.AuthenticationFailed()))
        assertTrue(VideoPlaybackPolicy.isFatal(wrapped))
    }

    @Test fun otherReadFailuresKeepMedia3DefaultRetries() {
        listOf(
            IOException(),
            EOFException(),
            DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED),
            IOException(RuntimeException()),
        ).forEach { assertFalse(it.toString(), VideoPlaybackPolicy.isFatal(it)) }
    }

    @Test fun selfReferencingCausesDoNotLoop() {
        val looping = LoopingException()
        assertFalse(VideoPlaybackPolicy.isFatal(looping))
    }

    @Test fun bufferValuesAreTheApprovedOnes() {
        assertEquals(32 * 1024 * 1024, VideoPlaybackPolicy.TARGET_BUFFER_BYTES)
        assertEquals(5_000, VideoPlaybackPolicy.MIN_BUFFER_MS)
        assertEquals(30_000, VideoPlaybackPolicy.MAX_BUFFER_MS)
        assertEquals(1_000, VideoPlaybackPolicy.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(1_000, VideoPlaybackPolicy.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
    }

    /** A cause chain that never ends: each exception reports a new one. */
    private class LoopingException(
        private val depth: Int = 0,
    ) : IOException() {
        override val cause: Throwable get() = LoopingException(depth + 1)
    }
}
