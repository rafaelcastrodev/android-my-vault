package dev.myvault.data.video

import androidx.media3.common.PlaybackException
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.storage.StorageException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class VideoErrorsTest {
    @Test fun decoderAndContainerCodesMeanUnsupported() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        ).forEach { assertEquals(VideoFailure.UNSUPPORTED, VideoErrors.classify(it, null)) }
    }

    @Test fun readAndMalformedDataCodesMeanUnreadable() {
        listOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_UNSPECIFIED,
        ).forEach { assertEquals(VideoFailure.UNREADABLE, VideoErrors.classify(it, IOException())) }
    }

    @Test fun vaultFailuresAreUnreadableWhateverTheCode() {
        listOf(
            VaultCryptoException.AuthenticationFailed(),
            StorageException.ObjectMissing(),
            VideoSessionClosedException(),
        ).forEach {
            assertEquals(
                VideoFailure.UNREADABLE,
                VideoErrors.classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, it),
            )
        }
    }

    @Test fun aVideoNeedsAtLeastOneSupportedVideoTrack() {
        assertFalse(VideoErrors.hasSupportedVideo(emptyList()))
        assertFalse(VideoErrors.hasSupportedVideo(listOf(false, false)))
        assertTrue(VideoErrors.hasSupportedVideo(listOf(false, true)))
    }
}
