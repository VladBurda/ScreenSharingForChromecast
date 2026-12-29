package io.github.vladburda.chromecastshare

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import io.github.vladburda.chromecastshare.stream.AnnexB
import io.github.vladburda.chromecastshare.stream.LiveStream
import io.github.vladburda.chromecastshare.stream.VideoFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Captures the screen and feeds H.264 into the stream.
 *
 * Android delivers a new picture only when something on the screen changes. A live stream needs
 * frames all the time, so a GPU step in between repeats the last picture at a fixed rate:
 *
 *     virtual display -> SurfaceTexture -> OpenGL -> encoder
 *
 * The virtual display always has the shape of a TV. Android fits the phone into it, upright or
 * sideways, so turning the phone needs no code here.
 */
class ScreenCapture(
    private val projection: MediaProjection,
    private val stream: LiveStream,
    bitrate: Int,
    private val onError: (Exception) -> Unit,
) {
    private val encoderThread = HandlerThread("video-encoder").apply { start() }
    private val drawThread = HandlerThread("screen-draw").apply { start() }
    private val drawHandler = Handler(drawThread.looper)
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val size: Size
    private val encoderSurface: Surface
    private var painter: FramePainter? = null
    private var display: VirtualDisplay? = null
    private var frame = 0L
    private var segment = -1L
    private var startedAt = 0L

    @Volatile
    private var stopped = false

    init {
        val video = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
        size = SIZES.firstOrNull { video != null && video.areSizeAndRateSupported(it.width, it.height, FPS.toDouble()) }
            ?: SIZES.last()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0) // real time
        format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        // Only a fallback. The drawing loop asks for each key frame.
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        codec.setCallback(EncoderCallback(), Handler(encoderThread.looper))
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = codec.createInputSurface()
        } catch (err: Exception) {
            codec.release()
            encoderThread.quit()
            drawThread.quit()
            throw err
        }
        Log.i(TAG, "Encoder ${codec.name}, $size")
    }

    fun start() {
        codec.start()
        drawHandler.post {
            guarded {
                val painter = FramePainter(encoderSurface, size).also { painter = it }
                display = projection.createVirtualDisplay(
                    "chromecast-share", size.width, size.height, DENSITY_DPI,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    painter.input, null, null,
                )
                startedAt = SystemClock.uptimeMillis()
                draw()
            }
        }
    }

    private fun draw() {
        if (stopped) return
        guarded {
            // Compared by segment and not by frame, because a slow phone skips frames.
            if (frame / KEY_FRAME_EVERY != segment) {
                segment = frame / KEY_FRAME_EVERY
                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }
            painter?.paint(System.nanoTime())
            // Counted from the start, so that rounding does not add up. Late frames are skipped.
            val elapsed = SystemClock.uptimeMillis() - startedAt
            frame = maxOf(frame + 1, elapsed * FPS / 1000)
            drawHandler.postAtTime(::draw, startedAt + frame * 1000 / FPS)
        }
    }

    fun stop() {
        stopped = true
        val done = CountDownLatch(1)
        drawHandler.post {
            display?.release()
            painter?.release()
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        drawThread.quitSafely()
        try {
            codec.stop()
        } catch (err: IllegalStateException) {
            Log.w(TAG, "The encoder had already failed", err)
        }
        codec.release()
        encoderSurface.release()
        encoderThread.quitSafely()
    }

    private inline fun guarded(step: () -> Unit) {
        try {
            step()
        } catch (err: Exception) {
            if (!stopped) onError(err)
        }
    }

    private inner class EncoderCallback : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = guarded {
            val sets = listOf("csd-0", "csd-1").mapNotNull { format.getByteBuffer(it) }
                .fold(ByteArray(0)) { all, part -> all + ByteArray(part.remaining()).also(part::get) }
            val (sps, pps) = checkNotNull(AnnexB.parameterSets(sets)) { "The encoder gave no parameter sets" }
            stream.setVideoFormat(VideoFormat(size.width, size.height, sps, pps))
        }

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) =
            guarded {
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (info.size > 0 && !config) {
                    val buffer = checkNotNull(codec.getOutputBuffer(index))
                    buffer.position(info.offset).limit(info.offset + info.size)
                    val data = ByteArray(info.size).also(buffer::get)
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    stream.addVideo(info.presentationTimeUs, data, key)
                }
                codec.releaseOutputBuffer(index, false)
            }

        override fun onError(codec: MediaCodec, err: MediaCodec.CodecException) {
            if (!stopped) onError(err)
        }
    }

    private companion object {
        const val TAG = "ScreenCapture"
        const val FPS = 30
        const val KEY_FRAME_EVERY = LiveStream.SEGMENT_MS * FPS / 1000
        const val DENSITY_DPI = 320
        val SIZES = listOf(Size(1920, 1080), Size(1280, 720))
    }
}
