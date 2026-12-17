package dev.myvault.testing

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Test media written only to app-private directories (never to shared
 * storage): a noisy JPEG and an H.264 MP4 encoded with MediaCodec/MediaMuxer.
 */
object MediaFixtures {
    /** Noise blocks, so the JPEG bytes are unique and hard to compress. */
    fun writeJpeg(
        file: File,
        width: Int,
        height: Int,
        seed: Int,
    ) {
        val random = Random(seed)
        val pixels = IntArray(width * height)
        val block = 8
        for (by in 0 until height step block) {
            for (bx in 0 until width step block) {
                val color = 0xFF000000.toInt() or random.nextInt(0x1000000)
                for (y in by until minOf(by + block, height)) {
                    for (x in bx until minOf(bx + block, width)) pixels[y * width + x] = color
                }
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    /** [frames] frames of a moving gradient at 30 fps, H.264 in MP4. */
    fun writeMp4(
        file: File,
        width: Int = 320,
        height: Int = 240,
        frames: Int = 45,
    ) {
        val format =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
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
                            fillFrame(checkNotNull(codec.getInputImage(input)), frame)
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
    }

    private fun fillFrame(
        image: android.media.Image,
        frame: Int,
    ) {
        image.planes.forEachIndexed { index, plane ->
            val buffer = plane.buffer
            val planeWidth = if (index == 0) image.width else image.width / 2
            val planeHeight = if (index == 0) image.height else image.height / 2
            for (y in 0 until planeHeight) {
                for (x in 0 until planeWidth) {
                    val value =
                        if (index == 0) (x + y + frame * 8) and 0xFF else (128 + ((x * 4 + frame) and 0x3F) - 32)
                    buffer.put(y * plane.rowStride + x * plane.pixelStride, value.toByte())
                }
            }
        }
    }

    fun sha256(file: File): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest()
    }

    private const val FPS = 30
    private const val TIMEOUT_US = 10_000L
}
