package dev.myvault.data.viewer

import dev.myvault.data.media.InMemoryMediaRepository
import dev.myvault.data.media.media
import dev.myvault.data.thumbnail.ThumbnailFixture
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.MediaScope
import dev.myvault.domain.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SessionPhotoViewerTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var fixture: ThumbnailFixture
    private lateinit var ref: PhotoRef
    private val discards = AtomicInteger()
    private var onDecode: (SeekableByteChannel, () -> Boolean) -> String = { channel, allowed ->
        check(allowed())
        val bytes = ByteBuffer.allocate(4)
        channel.read(bytes)
        "pixels"
    }
    private lateinit var channel: SeekableByteChannel

    @Before fun setUp() {
        fixture = ThumbnailFixture(folder.newFolder())
        fixture.unlock()
        ref = PhotoRef(fixture.addItem(byteArrayOf(1, 2, 3, 4), null), Instant.EPOCH)
    }

    @After fun tearDown() = fixture.close()

    private fun viewer() =
        SessionPhotoViewer(
            fixture.session,
            { it.data.media },
            fixture.store,
            object : PhotoDecoder<String> {
                override fun decode(
                    channel: SeekableByteChannel,
                    canRead: () -> Boolean,
                ): String {
                    this@SessionPhotoViewerTest.channel = channel
                    return onDecode(channel, canRead)
                }

                override fun discard(image: String) {
                    discards.incrementAndGet()
                }
            },
        )

    @Test fun loadingClosesTheChannelAndDoesNotCache() =
        runBlocking {
            val viewer = viewer()
            repeat(2) {
                assertEquals("pixels", viewer.load(ref, 0))
                assertFalse(channel.isOpen)
            }
            assertEquals(0, discards.get())
        }

    @Test fun changedGenerationDiscardsTheDecodedResult() =
        runBlocking {
            onDecode = { _, _ ->
                fixture.session.lock()
                "late"
            }
            assertTrue(runCatching { viewer().load(ref, 0) }.isFailure)
            assertEquals(1, discards.get())
            assertFalse(channel.isOpen)
        }

    @Test fun cancellationClosesAndDiscardsNonCooperativeDecode() =
        runBlocking {
            val entered = CountDownLatch(1)
            val finish = CountDownLatch(1)
            onDecode = { _, _ ->
                entered.countDown()
                check(finish.await(5, TimeUnit.SECONDS))
                "late"
            }
            val request = async { viewer().load(ref, 0) }
            // Start async before waiting on the worker.
            kotlinx.coroutines.yield()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            request.cancel()
            withTimeout(5_000) { while (channel.isOpen) delay(5) }
            finish.countDown()
            request.cancelAndJoin()
            assertEquals(1, discards.get())
            assertFalse(channel.isOpen)
        }

    @Test fun concurrentRequestsSerializeTheirDecodes() =
        runBlocking {
            val entered = CountDownLatch(1)
            val attemptedSecond = CountDownLatch(1)
            val secondDecoded = CountDownLatch(1)
            val finish = CountDownLatch(1)
            val count = AtomicInteger()
            onDecode = { _, _ ->
                if (count.incrementAndGet() == 1) {
                    entered.countDown()
                    check(finish.await(5, TimeUnit.SECONDS))
                } else {
                    secondDecoded.countDown()
                }
                "pixels"
            }
            val viewer = viewer()
            val first = async(Dispatchers.Default) { viewer.load(ref, 0) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val second =
                async(Dispatchers.Default) {
                    attemptedSecond.countDown()
                    viewer.load(ref, 0)
                }
            assertTrue(attemptedSecond.await(5, TimeUnit.SECONDS))
            assertFalse(secondDecoded.await(100, TimeUnit.MILLISECONDS))
            finish.countDown()
            assertEquals("pixels", first.await())
            assertEquals("pixels", second.await())
            assertEquals(2, count.get())
        }

    @Test fun lockedSessionNeverOpensOrDecodes() =
        runBlocking {
            fixture.session.lock()
            onDecode = { _, _ -> error("must not decode") }
            assertTrue(runCatching { viewer().load(ref, 0) }.isFailure)
            assertEquals(0, discards.get())
        }

    @Test fun neighboursStayInsideTheScope() =
        runBlocking {
            val media = InMemoryMediaRepository()

            fun at(seconds: Long) = Instant.EPOCH.plusSeconds(seconds)
            media.put(media("a", at(1), folderId = "f"))
            media.put(media("b", at(2)))
            media.put(media("c", at(3), MediaKind.VIDEO, folderId = "f"))
            media.put(media("d", at(4), folderId = "g"))
            media.put(media("e", at(5), folderId = "f"))
            media.put(media("h", at(6)))
            val viewer =
                SessionPhotoViewer(
                    fixture.session,
                    { media },
                    fixture.store,
                    object : PhotoDecoder<String> {
                        override fun decode(
                            channel: SeekableByteChannel,
                            canRead: () -> Boolean,
                        ): String = error("not used")

                        override fun discard(image: String) = Unit
                    },
                )
            val generation = fixture.session.currentGeneration()
            val anchor = PhotoRef("d", at(4))

            val all = viewer.neighbors(anchor, SortOrder.OLDEST_FIRST, MediaScope.All, generation)
            val folder = viewer.neighbors(anchor, SortOrder.OLDEST_FIRST, MediaScope.InFolder("f"), generation)
            val unfiled = viewer.neighbors(anchor, SortOrder.NEWEST_FIRST, MediaScope.Unfiled, generation)

            assertEquals(listOf("b", "e"), listOf(all.previous?.id, all.next?.id))
            // The video "c" is skipped; the anchor itself is in another folder.
            assertEquals(listOf("a", "e"), listOf(folder.previous?.id, folder.next?.id))
            assertEquals(listOf("h", "b"), listOf(unfiled.previous?.id, unfiled.next?.id))
        }
}
