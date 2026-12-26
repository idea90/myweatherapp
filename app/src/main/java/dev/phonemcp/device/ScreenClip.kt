package dev.phonemcp.device

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * Turns captured pictures into a short MP4 (H.264). Phone MCP doesn't record the screen with Android's recorder,
 * because each picture has to be checked and masked (blocked apps, the user's own windows) before it leaves the phone.
 */
object ScreenClip {
    class Picture(val bitmap: Bitmap, val atMs: Long)

    /** How long the last picture stays, so an AI that samples one picture a second still sees where the screen ended up. */
    const val HOLD_MS = 1_000L
    private const val WAIT_US = 10_000L
    private const val MAX_WAITS = 500

    /** Encoders want sizes in whole blocks. The rest is black at the right and bottom, so coordinates stay the same. */
    fun padded(size: Int) = (size + 15) / 16 * 16

    /** All [pictures] must have the same size. */
    fun encode(pictures: List<Picture>, file: File): ByteArray {
        require(pictures.isNotEmpty())
        val w = padded(pictures[0].bitmap.width); val h = padded(pictures[0].bitmap.height)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 4).coerceIn(500_000, 4_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, 3)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val start = pictures[0].atMs
        val frames = pictures.map { it.bitmap to it.atMs - start } + (pictures.last().bitmap to pictures.last().atMs - start + HOLD_MS)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val out = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            var track = -1
            var next = 0
            var waits = 0
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (next <= frames.size) {
                    val i = codec.dequeueInputBuffer(WAIT_US)
                    if (i >= 0) {
                        if (next < frames.size) {
                            val (bitmap, at) = frames[next]
                            fill(checkNotNull(codec.getInputImage(i)) { "the video encoder gave no picture buffer" }, bitmap, w, h)
                            codec.queueInputBuffer(i, 0, w * h * 3 / 2, at * 1000, 0)
                        } else {
                            codec.queueInputBuffer(i, 0, 0, frames.last().second * 1000 + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        }
                        next++
                    }
                }
                val o = codec.dequeueOutputBuffer(info, WAIT_US)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = out.addTrack(codec.outputFormat)
                    out.start()
                } else if (o >= 0) {
                    waits = 0
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (info.size > 0 && !config && track >= 0) out.writeSampleData(track, checkNotNull(codec.getOutputBuffer(o)), info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else {
                    check(++waits < MAX_WAITS) { "the video encoder stopped answering" }
                }
            }
            out.stop()
            return file.readBytes()
        } finally {
            runCatching { codec.release() }
            runCatching { muxer?.release() }
            file.delete()
        }
    }

    /** RGB to video-range BT.601 YUV, into whatever layout the encoder uses. */
    private fun fill(image: Image, bitmap: Bitmap, w: Int, h: Int) {
        val bw = bitmap.width; val bh = bitmap.height
        val px = IntArray(bw * bh)
        bitmap.getPixels(px, 0, bw, 0, 0, bw, bh)
        fun at(x: Int, y: Int) = if (x < bw && y < bh) px[y * bw + x] else 0
        val (luma, cb, cr) = image.planes
        for (y in 0 until h) {
            val row = y * luma.rowStride
            for (x in 0 until w) {
                val c = at(x, y)
                val r = c shr 16 and 0xff; val g = c shr 8 and 0xff; val b = c and 0xff
                luma.buffer.put(row + x * luma.pixelStride, ((66 * r + 129 * g + 25 * b + 128 shr 8) + 16).toByte())
            }
        }
        for (y in 0 until h / 2) for (x in 0 until w / 2) {
            val c = at(x * 2, y * 2)
            val r = c shr 16 and 0xff; val g = c shr 8 and 0xff; val b = c and 0xff
            cb.buffer.put(y * cb.rowStride + x * cb.pixelStride, ((-38 * r - 74 * g + 112 * b + 128 shr 8) + 128).toByte())
            cr.buffer.put(y * cr.rowStride + x * cr.pixelStride, ((112 * r - 94 * g - 18 * b + 128 shr 8) + 128).toByte())
        }
    }
}
