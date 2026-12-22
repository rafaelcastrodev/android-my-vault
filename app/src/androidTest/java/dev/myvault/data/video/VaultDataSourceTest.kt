package dev.myvault.data.video

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.core.crypto.VaultCryptoException
import dev.myvault.core.storage.StorageException
import dev.myvault.testing.VaultTestRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import kotlin.random.Random

/** The Media3 adapter and retry policy with real DataSpecs, over an object in the test app's vault. */
@RunWith(AndroidJUnit4::class)
class VaultDataSourceTest {
    @get:Rule val vault = VaultTestRule(VaultTestRule.Initial.UNLOCKED)
    private val content = Random(3).nextBytes(200_000)

    private fun factory(listener: TransferListener? = null): VaultDataSource.Factory<*> {
        val container = vault.container
        val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
        val name =
            runBlocking {
                container.objectStore.reserve(ObjectKind.CONTENT).use { reservation ->
                    container.objectStore.write(reservation, cipher, content.size.toLong()) { it.write(content) }.name
                }
            }
        return VaultDataSource.Factory(
            container.session,
            container.objectStore,
            name,
            container.session.currentGeneration(),
            listener,
        )
    }

    private fun spec(
        position: Long,
        length: Long = C.LENGTH_UNSET.toLong(),
    ) = DataSpec
        .Builder()
        .setUri(Uri.parse(VaultDataSource.URI))
        .setPosition(position)
        .setLength(length)
        .build()

    @Test fun readsARangeAndReportsTransfersWithTheOpaqueUri() {
        var started = 0
        var ended = 0
        var transferred = 0L
        val listener =
            object : TransferListener {
                override fun onTransferInitializing(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) = Unit

                override fun onTransferStart(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) {
                    assertTrue(!isNetwork)
                    started++
                }

                override fun onBytesTransferred(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                    bytesTransferred: Int,
                ) {
                    transferred += bytesTransferred
                }

                override fun onTransferEnd(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                ) {
                    ended++
                }
            }
        val source = factory(listener).createDataSource()
        assertEquals(150_000L, source.open(spec(50_000)))
        assertEquals(VaultDataSource.URI, source.uri.toString())
        val out = ByteArray(150_000)
        var total = 0
        while (true) {
            val count = source.read(out, total, minOf(10_000, out.size - total).coerceAtLeast(1))
            if (count == C.RESULT_END_OF_INPUT) break
            total += count
        }
        assertArrayEquals(content.copyOfRange(50_000, 200_000), out)
        source.close()
        assertNull(source.uri)
        assertEquals(1, started)
        assertEquals(1, ended)
        assertEquals(150_000L, transferred)
    }

    @Test fun positionPastTheEndIsAnOutOfRangeDataSourceException() {
        val source = factory().createDataSource()
        try {
            source.open(spec(content.size + 1L))
            fail("expected out of range")
        } catch (e: DataSourceException) {
            assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, e.reason)
        } finally {
            source.close()
        }
    }

    @Test fun lockedSessionFailsTheOpen() {
        val source = factory().createDataSource()
        vault.container.vaultAccess.lock()
        try {
            source.open(spec(0))
            fail("expected closed session")
        } catch (_: VideoSessionClosedException) {
            // Never retried.
        } finally {
            source.close()
        }
    }

    @Test fun retryPolicyGivesUpOnVaultFailuresOnly() {
        val policy = VideoLoadErrorPolicy()

        fun delayFor(error: IOException): Long =
            policy.getRetryDelayMsFor(
                LoadErrorHandlingPolicy.LoadErrorInfo(
                    LoadEventInfo.Builder(LoadEventInfo.getNewId(), spec(0), 0).build(),
                    MediaLoadData(C.DATA_TYPE_MEDIA),
                    error,
                    1,
                ),
            )
        assertEquals(C.TIME_UNSET, delayFor(VaultCryptoException.AuthenticationFailed()))
        assertEquals(C.TIME_UNSET, delayFor(StorageException.ObjectMissing()))
        assertEquals(C.TIME_UNSET, delayFor(VideoSessionClosedException()))
        assertEquals(C.TIME_UNSET, delayFor(IOException(VaultCryptoException.Truncated())))
        // Media3's default: retry at once, then back off ((errorCount - 1) s, at most 5 s).
        assertEquals(0L, delayFor(IOException()))
    }
}
