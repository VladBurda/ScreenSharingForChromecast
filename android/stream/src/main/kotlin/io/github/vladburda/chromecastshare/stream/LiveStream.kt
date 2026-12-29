package io.github.vladburda.chromecastshare.stream

import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Turns encoded frames into a live HLS stream that is kept in memory.
 *
 * All times are in microseconds on one clock that picture and sound share. Encoders may call
 * in from different threads.
 */
class LiveStream(private val withAudio: Boolean, private val bitrate: Int) {
    private class Frame(val timeUs: Long, val data: ByteArray, val key: Boolean)

    private class Segment(val number: Int, val seconds: Double, val data: ByteArray)

    private var videoFormat: VideoFormat? = null
    private var audioFormat: AudioFormat? = null
    private val video = ArrayDeque<Frame>()
    private val audio = ArrayDeque<Frame>()
    private val segments = ArrayDeque<Segment>()
    private var init: ByteArray? = null
    private var originUs = 0L
    private var made = 0

    val segmentsMade: Int @Synchronized get() = made

    @Synchronized
    fun setVideoFormat(format: VideoFormat) {
        videoFormat = format
    }

    @Synchronized
    fun setAudioFormat(format: AudioFormat) {
        audioFormat = format
    }

    /** `data` is one H.264 picture with start codes, as an Android encoder delivers it. */
    @Synchronized
    fun addVideo(timeUs: Long, data: ByteArray, key: Boolean) {
        if (video.isEmpty() && !key) return // nothing can be decoded before a key frame
        if (video.isNotEmpty() && timeUs <= video.last().timeUs) return
        video += Frame(timeUs, AnnexB.toMp4Sample(data), key)
        cut()
    }

    /** `data` is one raw AAC frame. */
    @Synchronized
    fun addAudio(timeUs: Long, data: ByteArray) {
        audio += Frame(timeUs, data, true)
        cut()
    }

    /** The content of a file of the stream, or null if there is no such file (any more). */
    @Synchronized
    fun file(name: String): ByteArray? = when (name) {
        MASTER -> if (made > 0) master().toByteArray() else null
        PLAYLIST -> if (made > 0) playlist().toByteArray() else null
        INIT -> init
        else -> SEGMENT_NAME.matchEntire(name)?.let { match ->
            segments.firstOrNull { it.number == match.groupValues[1].toInt() }?.data
        }
    }

    private fun cut() {
        while (true) {
            val picture = videoFormat ?: return
            val sound = if (withAudio) audioFormat ?: return else null
            val start = video.firstOrNull()?.timeUs ?: return
            val end = video.firstOrNull { it.key && it.timeUs >= start + MIN_SEGMENT_US }?.timeUs
                ?: return
            if (sound != null) {
                // The sound encoder runs behind. Wait for it, but not for ever.
                val complete = audio.isNotEmpty() && audio.last().timeUs >= end
                if (!complete && video.last().timeUs < end + MAX_WAIT_US) return
            }
            if (init == null) {
                originUs = start
                init = Fmp4.initSegment(picture, sound)
            }
            publish(start, end, sound)
        }
    }

    private fun publish(start: Long, end: Long, sound: AudioFormat?) {
        val pictures = mutableListOf<Sample>()
        while (video.first().timeUs < end) {
            val frame = video.removeFirst()
            val length = videoTicks(video.first().timeUs) - videoTicks(frame.timeUs)
            pictures += Sample(frame.data, length.toInt(), frame.key)
        }

        var sounds: TrackRun? = null
        if (sound != null) {
            while (audio.isNotEmpty() && audio.first().timeUs < originUs) audio.removeFirst()
            val first = audio.firstOrNull()?.timeUs
            val samples = mutableListOf<Sample>()
            while (audio.isNotEmpty() && audio.first().timeUs < end) {
                samples += Sample(audio.removeFirst().data, AAC_FRAME, true)
            }
            if (first != null) {
                // Rounded to the nearest sample, so that segments join without a gap.
                val offset = ((first - originUs) * sound.sampleRate / 1e6).let(Math::round)
                sounds = TrackRun(offset, samples)
            }
        }

        val number = made++
        val data = Fmp4.segment(number + 1, TrackRun(videoTicks(start), pictures), sounds)
        segments += Segment(number, (end - start) / 1e6, data)
        while (segments.size > KEPT_SEGMENTS) segments.removeFirst()
    }

    private fun videoTicks(timeUs: Long) = (timeUs - originUs) * Fmp4.VIDEO_TIMESCALE / 1_000_000

    /** Names the codecs, so that the player knows from the start that there is sound. */
    private fun master(): String {
        val picture = checkNotNull(videoFormat)
        val codecs = listOfNotNull(picture.codec, audioFormat?.takeIf { withAudio }?.codec)
        return "#EXTM3U\n#EXT-X-VERSION:7\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=${bitrate * 11 / 10}," +
            "RESOLUTION=${picture.width}x${picture.height}," +
            "CODECS=\"${codecs.joinToString(",")}\"\n$PLAYLIST\n"
    }

    private fun playlist(): String {
        val listed = segments.takeLast(LISTED_SEGMENTS)
        val longest = max(1, listed.maxOf { it.seconds }.roundToInt())
        return buildString {
            append("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:$longest\n")
            append("#EXT-X-MEDIA-SEQUENCE:${listed.first().number}\n")
            append("#EXT-X-INDEPENDENT-SEGMENTS\n#EXT-X-MAP:URI=\"$INIT\"\n")
            for (segment in listed) {
                append("#EXTINF:%.6f,\n".format(Locale.ROOT, segment.seconds))
                append("seg%06d.m4s\n".format(Locale.ROOT, segment.number))
            }
        }
    }

    companion object {
        const val MASTER = "master.m3u8"
        const val PLAYLIST = "live.m3u8"
        const val INIT = "init.mp4"

        /** Ask the encoder for a key frame this often. Each one starts a segment. */
        const val SEGMENT_MS = 500L

        /** The box refuses to start with less. */
        const val READY_SEGMENTS = 3

        const val AAC_FRAME = 1024

        // An encoder may place a key frame a little early.
        private const val MIN_SEGMENT_US = SEGMENT_MS * 1000 * 8 / 10
        private const val MAX_WAIT_US = 1_000_000L

        // 20 seconds. A TV box plays several seconds behind, and stalls when it falls off the
        // end of the playlist. A few more stay available for a box that is still loading them.
        private const val LISTED_SEGMENTS = 40
        private const val KEPT_SEGMENTS = LISTED_SEGMENTS + 6
        private val SEGMENT_NAME = Regex("""seg(\d{6,9})\.m4s""")
    }
}
