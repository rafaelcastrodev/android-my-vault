package dev.myvault.testing

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.myvault.app.AppContainer
import dev.myvault.core.crypto.ObjectKind
import dev.myvault.data.media.RoomMediaRepository
import dev.myvault.domain.model.MediaKind
import dev.myvault.domain.model.NewMediaItem
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import kotlin.random.Random

/**
 * Test videos written only to app-private directories: H.264 in MP4 encoded
 * with MediaCodec from luma noise, so the encoder spends the requested bit
 * rate. MediaMuxer writes `moov` after `mdat`.
 */
object VideoFixtures {
    /** Plaintext size and duration of a generated video. */
    class Video(
        val file: File,
        val durationMs: Long,
    ) {
        val size: Long get() = file.length()
    }

    fun writeNoiseMp4(
        file: File,
        width: Int,
        height: Int,
        seconds: Int,
        bitRate: Int,
        seed: Int = 1,
    ): Video {
        val frames = seconds * FPS
        val format =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
        // Rows are copied from a random pool at random offsets: cheap to produce, costly to encode.
        val random = Random(seed)
        val pool = random.nextBytes(POOL_SIZE)
        val gray = ByteArray(width) { 128.toByte() }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var track = -1
            var frame = 0
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                if (!inputDone) {
                    val input = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (input >= 0) {
                        val pts = frame * 1_000_000L / FPS
                        if (frame == frames) {
                            codec.queueInputBuffer(input, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            fill(checkNotNull(codec.getInputImage(input)), pool, gray, random)
                            codec.queueInputBuffer(input, 0, width * height * 3 / 2, pts, 0)
                            frame++
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }

                    output >= 0 -> {
                        val buffer = checkNotNull(codec.getOutputBuffer(output))
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(output, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            codec.stop()
            muxer.stop()
        } finally {
            codec.release()
            muxer.release()
        }
        return Video(file, seconds * 1000L)
    }

    /** Noise in Y; U and V at 128 (contiguous writes over interleaved chroma set both). */
    private fun fill(
        image: android.media.Image,
        pool: ByteArray,
        gray: ByteArray,
        random: Random,
    ) {
        image.planes.forEachIndexed { index, plane ->
            val buffer = plane.buffer
            val rows = if (index == 0) image.height else image.height / 2
            val columns = if (index == 0) image.width else image.width / 2
            val span = (columns - 1) * plane.pixelStride + 1
            for (y in 0 until rows) {
                val offset = y * plane.rowStride
                val length = minOf(span, buffer.limit() - offset)
                if (length <= 0) break
                buffer.position(offset)
                if (index == 0) {
                    buffer.put(pool, random.nextInt(POOL_SIZE - length), length)
                } else {
                    buffer.put(gray, 0, minOf(length, gray.size))
                }
            }
        }
    }

    /**
     * Renames the `avc1` sample entry in `stsd` so no decoder matches the
     * track: the container still parses, the codec is unknown.
     */
    fun tamperCodec(file: File) {
        val bytes = file.readBytes()
        val stsd = indexOf(bytes, "stsd".toByteArray(), 0)
        check(stsd >= 0)
        val entry = indexOf(bytes, "avc1".toByteArray(), stsd)
        check(entry > stsd && entry - stsd < 64)
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(entry.toLong())
            raf.write("zvq1".toByteArray())
        }
    }

    private fun indexOf(
        data: ByteArray,
        pattern: ByteArray,
        from: Int,
    ): Int {
        outer@ for (i in from..data.size - pattern.size) {
            for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
            return i
        }
        return -1
    }

    /** Encrypts [video] into the app's vault and registers it; returns the item ID. */
    suspend fun store(
        container: AppContainer,
        video: Video,
        date: Instant = Instant.parse("2026-12-20T10:00:00Z"),
    ): String {
        val cipher = checkNotNull(container.session.withKeys { it.objectCipher })
        val repository = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)
        return container.objectStore.reserve(ObjectKind.CONTENT).use { reservation ->
            video.file.inputStream().use { container.objectStore.write(reservation, cipher, video.size, it) }
            repository
                .add(
                    NewMediaItem(
                        folderId = null,
                        objectName = reservation.name,
                        thumbnailName = null,
                        contentSha256 = null,
                        mimeType = "video/mp4",
                        kind = MediaKind.VIDEO,
                        fileSize = video.size,
                        originalDate = date,
                        durationMs = video.durationMs,
                        width = null,
                        height = null,
                        encryptionVersion = 1,
                    ),
                ).id
        }
    }

    /** The encrypted file of item [id] in the app's vault. */
    suspend fun objectFile(
        container: AppContainer,
        id: String,
    ): File {
        val repository = RoomMediaRepository(checkNotNull(container.session.databaseOrNull()).database)
        val item = checkNotNull(repository.get(id))
        return File(VaultTestRule.vaultDirectory(), "objects/${item.objectName}")
    }

    /** Flips one byte of ciphertext at [fraction] of the file, inside a content segment. */
    fun corrupt(
        file: File,
        fraction: Double,
    ) {
        RandomAccessFile(file, "rw").use { raf ->
            val offset = (raf.length() * fraction).toLong()
            raf.seek(offset)
            val original = raf.read()
            raf.seek(offset)
            raf.write(original xor 0x55)
        }
    }

    private const val FPS = 30
    private const val TIMEOUT_US = 10_000L
    private const val POOL_SIZE = 8 * 1024 * 1024
}
