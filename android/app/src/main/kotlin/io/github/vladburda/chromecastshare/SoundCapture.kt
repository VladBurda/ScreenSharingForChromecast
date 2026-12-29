package io.github.vladburda.chromecastshare

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import io.github.vladburda.chromecastshare.stream.LiveStream
import io.github.vladburda.chromecastshare.stream.PcmClock
import kotlin.concurrent.thread
import io.github.vladburda.chromecastshare.stream.AudioFormat as StreamAudioFormat

/**
 * Captures what other apps play and feeds AAC into the stream.
 *
 * Android leaves out calls, and apps can forbid the capture of their sound.
 */
@SuppressLint("MissingPermission") // ShareService checks RECORD_AUDIO
class SoundCapture(
    projection: MediaProjection,
    private val stream: LiveStream,
    private val onError: (Exception) -> Unit,
) {
    private val record: AudioRecord = AudioRecord.Builder()
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build(),
        )
        .setBufferSizeInBytes(RATE * FRAME_BYTES / 4)
        .setAudioPlaybackCaptureConfig(
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build(),
        )
        .build()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var worker: Thread? = null
    private var startNs = 0L
    private var framesOut = 0L

    @Volatile
    private var stopped = false

    init {
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Sound capture is not available" }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        } catch (err: Exception) {
            record.release()
            throw err
        }
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    fun start() {
        codec.start()
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Sound capture did not start" }
        startNs = System.nanoTime()
        worker = thread(name = "sound") {
            try {
                run()
            } catch (err: Exception) {
                if (!stopped) onError(err)
            }
        }
    }

    private fun run() {
        val clock = PcmClock(RATE, startNs)
        val chunk = ByteArray(RATE / 50 * FRAME_BYTES) // 20 ms
        while (!stopped) {
            val count = record.read(chunk, 0, chunk.size, AudioRecord.READ_NON_BLOCKING)
            check(count >= 0) { "Sound capture failed ($count)" }
            when (val action = clock.advance(count / FRAME_BYTES, System.nanoTime())) {
                PcmClock.Action.Drop -> Unit
                is PcmClock.Action.Pass -> {
                    encode(ByteArray(action.silenceBefore * FRAME_BYTES), action.silenceBefore * FRAME_BYTES)
                    encode(chunk, count)
                }
            }
            drain()
            if (count < chunk.size) Thread.sleep(10)
        }
    }

    private fun encode(data: ByteArray, count: Int) {
        var at = 0
        while (at < count && !stopped) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) {
                drain()
                continue
            }
            val buffer = checkNotNull(codec.getInputBuffer(index))
            // Whole samples only, also when the size of the buffer is odd.
            val part = minOf(count - at, buffer.remaining() / FRAME_BYTES * FRAME_BYTES)
            buffer.put(data, at, part)
            codec.queueInputBuffer(index, 0, part, System.nanoTime() / 1000, 0)
            at += part
        }
    }

    private fun drain() {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val config = checkNotNull(codec.outputFormat.getByteBuffer("csd-0"))
                stream.setAudioFormat(
                    StreamAudioFormat(RATE, CHANNELS, ByteArray(config.remaining()).also(config::get)),
                )
            } else if (index < 0) {
                return
            } else {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = checkNotNull(codec.getOutputBuffer(index))
                    buffer.position(info.offset).limit(info.offset + info.size)
                    // Timed by counting. PcmClock makes sure that the count follows the clock.
                    val time = startNs / 1000 + framesOut++ * LiveStream.AAC_FRAME * 1_000_000L / RATE
                    stream.addAudio(time, ByteArray(info.size).also(buffer::get))
                }
                codec.releaseOutputBuffer(index, false)
            }
        }
    }

    fun stop() {
        stopped = true
        worker?.join(2000)
        record.release()
        codec.release()
    }

    private companion object {
        const val RATE = 48_000
        const val CHANNELS = 2
        const val FRAME_BYTES = 2 * CHANNELS
        const val BITRATE = 160_000
    }
}
