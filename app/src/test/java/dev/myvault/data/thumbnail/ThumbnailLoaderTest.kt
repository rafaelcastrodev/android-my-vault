package dev.myvault.data.thumbnail

import dev.myvault.core.crypto.ObjectKind
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.ThumbnailRef
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** ADR 0013, D4–D6: the loader with the real store and cipher, a fake decoder and repairer. */
class ThumbnailLoaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fixture: ThumbnailFixture
    private lateinit var loader: ThumbnailLoader<String>

    /** Arrays handed to the decoder, kept to check they were wiped. */
    private val decodedArrays = mutableListOf<ByteArray>()
    private val targets = mutableListOf<ThumbnailTarget>()
    private var onDecode: () -> Unit = {}
    private val repairs = mutableListOf<Pair<String, String?>>()
    private var repairResult: (String, String?) -> String? = { _, _ -> null }

    @Before
    fun setUp() {
        fixture = ThumbnailFixture(folder.newFolder("vault"))
        loader =
            ThumbnailLoader(
                session = fixture.session,
                store = fixture.store,
                repairer = { id, failed ->
                    repairs += id to failed
                    repairResult(id, failed)
                },
                decoder = { bytes, length, target ->
                    decodedArrays += bytes
                    targets += target
                    onDecode()
                    val text = String(bytes, 0, length, Charsets.US_ASCII)
                    if (text.startsWith(MAGIC)) text else null
                },
            )
        fixture.unlock()
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    private fun load(
        ref: ThumbnailRef,
        target: ThumbnailTarget = ThumbnailTarget(200, 200),
    ): String = runBlocking { loader.load(ref, target) }

    private fun failure(ref: ThumbnailRef): Throwable? = runCatching { load(ref) }.exceptionOrNull()

    private fun ref(name: String?) = ThumbnailRef(ITEM, MediaKind.IMAGE, name)

    @Test
    fun loadsTheStoredThumbnailAndWipesThePlaintextArray() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("one"))

        assertEquals("${MAGIC}one", load(ref(name)))

        val array = decodedArrays.single()
        assertEquals("exactly the plaintext size", image("one").size, array.size)
        assertTrue("wiped after decoding", array.all { it == 0.toByte() })
        assertTrue(repairs.isEmpty())
    }

    @Test
    fun decodeTargetIsBoundedToTheStoredSize() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("two"))
        load(ref(name), ThumbnailTarget(2_000, 100, hardware = true))
        assertEquals(ThumbnailTarget(512, 100, hardware = true), targets.single())
    }

    @Test
    fun refusedWhileLocked() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("three"))
        fixture.session.lock()
        assertTrue(failure(ref(name)) is ThumbnailUnavailableException.Locked)
        assertTrue(decodedArrays.isEmpty())
        assertTrue(repairs.isEmpty())
    }

    @Test
    fun lockDuringTheLoadDiscardsTheResult() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("four"))
        onDecode = { fixture.session.lock() }
        assertTrue(failure(ref(name)) is ThumbnailUnavailableException.Locked)
    }

    @Test
    fun missingThumbnailIsRebuiltAndLoaded() {
        val rebuilt = fixture.write(ObjectKind.THUMBNAIL, image("rebuilt"))
        repairResult = { _, _ -> rebuilt }
        val gone = "a".repeat(32)

        assertEquals("${MAGIC}rebuilt", load(ref(gone)))
        assertEquals(listOf(ITEM to gone), repairs)
    }

    @Test
    fun corruptedThumbnailIsRebuilt() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("five"))
        val file = fixture.layout.objectFile(ObjectKind.THUMBNAIL, name)
        val bytes = file.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        val rebuilt = fixture.write(ObjectKind.THUMBNAIL, image("six"))
        repairResult = { _, _ -> rebuilt }

        assertEquals("${MAGIC}six", load(ref(name)))
        assertEquals(listOf(ITEM to name), repairs)
    }

    @Test
    fun undecodableThumbnailIsRebuiltAndItsArrayWiped() {
        val name = fixture.write(ObjectKind.THUMBNAIL, "not an image".toByteArray())
        val rebuilt = fixture.write(ObjectKind.THUMBNAIL, image("seven"))
        repairResult = { _, _ -> rebuilt }

        assertEquals("${MAGIC}seven", load(ref(name)))
        assertEquals(2, decodedArrays.size)
        decodedArrays.forEach { array -> assertTrue(array.all { it == 0.toByte() }) }
    }

    @Test
    fun missingNameAndInvalidNameAreRebuilt() {
        val rebuilt = fixture.write(ObjectKind.THUMBNAIL, image("eight"))
        repairResult = { _, _ -> rebuilt }
        assertEquals("${MAGIC}eight", load(ref(null)))
        assertEquals("${MAGIC}eight", load(ref("../escape")))
        assertEquals(listOf(ITEM to null, ITEM to "../escape"), repairs)
    }

    @Test
    fun oversizedPlaintextIsNotAThumbnail() {
        val name = fixture.write(ObjectKind.THUMBNAIL, ByteArray(ThumbnailLoader.MAX_THUMBNAIL_BYTES + 1))
        assertTrue(failure(ref(name)) is ThumbnailUnavailableException.Unrecoverable)
        assertTrue("never decrypted into an array", decodedArrays.isEmpty())
        assertEquals(listOf(ITEM to name), repairs)
    }

    @Test
    fun failedRepairIsUnrecoverable() {
        assertTrue(failure(ref("b".repeat(32))) is ThumbnailUnavailableException.Unrecoverable)
        val broken = fixture.write(ObjectKind.THUMBNAIL, "junk".toByteArray())
        repairResult = { _, _ -> broken }
        assertTrue("the rebuilt one must load too", failure(ref(null)) is ThumbnailUnavailableException.Unrecoverable)
    }

    @Test
    fun storageErrorIsTransientAndNotRebuilt() {
        val name = fixture.write(ObjectKind.THUMBNAIL, image("nine"))
        val file = fixture.layout.objectFile(ObjectKind.THUMBNAIL, name)
        check(file.delete())
        check(file.mkdir()) // An unreadable object on both Windows and POSIX, without host ACL assumptions.
        assertTrue(failure(ref(name)) is ThumbnailUnavailableException.Transient)
        assertTrue(repairs.isEmpty())
    }

    private companion object {
        const val ITEM = "item-1"
        const val MAGIC = "IMG:"

        fun image(label: String) = (MAGIC + label).toByteArray(Charsets.US_ASCII)
    }
}
