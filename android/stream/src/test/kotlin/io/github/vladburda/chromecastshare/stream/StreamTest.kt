package io.github.vladburda.chromecastshare.stream

import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real H.264 and AAC in, a real HTTP server, and ffmpeg in the place of the TV box. */
class StreamTest {
    private val folder: File = Files.createTempDirectory("stream-test").toFile()

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output)
        return output
    }

    /** Ten seconds of test picture, a key frame every 15 frames, one list entry per frame. */
    private fun pictures(): List<ByteArray> {
        val file = File(folder, "video.h264")
        run(
            "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=30:duration=10",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-bf", "0", "-g", "15", "-sc_threshold", "0",
            "-x264-params", "slices=1:aud=1", file.path,
        )
        val start = byteArrayOf(0, 0, 0, 1)
        val frames = mutableListOf<ByteArray>()
        for (unit in AnnexB.split(file.readBytes())) {
            if (AnnexB.type(unit) == 9) frames += ByteArray(0)
            frames[frames.lastIndex] += start + unit
        }
        return frames
    }

    private fun sounds(): List<ByteArray> {
        val file = File(folder, "audio.aac")
        run(
            "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=1000:sample_rate=48000:duration=10",
            "-ac", "2", "-c:a", "aac", "-b:a", "160k", file.path,
        )
        val data = file.readBytes()
        val frames = mutableListOf<ByteArray>()
        var at = 0
        while (at < data.size) { // strip the 7 byte ADTS headers
            fun byte(i: Int) = data[at + i].toInt() and 0xff
            val length = ((byte(3) and 3) shl 11) or (byte(4) shl 3) or (byte(5) shr 5)
            frames += data.copyOfRange(at + 7, at + length)
            at += length
        }
        return frames
    }

    private fun feed(stream: LiveStream, withAudio: Boolean, audioLagUs: Long = 0) {
        val pictures = pictures()
        val (sps, pps) = checkNotNull(AnnexB.parameterSets(pictures[0]))
        stream.setVideoFormat(VideoFormat(640, 360, sps, pps))
        val base = 5_000_000L // the clock does not start at zero
        val events = mutableListOf<Pair<Long, () -> Unit>>()
        pictures.forEachIndexed { i, data ->
            val time = base + i * 1_000_000L / 30
            events += time to { stream.addVideo(time, data, i % 15 == 0) }
        }
        if (withAudio) {
            stream.setAudioFormat(AudioFormat(48000, 2, byteArrayOf(0x11, 0x90.toByte())))
            sounds().forEachIndexed { i, data ->
                val time = base - 100_000 + i * 1024L * 1_000_000 / 48000
                events += time + audioLagUs to { stream.addAudio(time, data) }
            }
        }
        events.sortedBy { it.first }.forEach { it.second() }
    }

    private fun get(url: String, method: String = "GET"): HttpURLConnection =
        (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5000
            readTimeout = 5000
        }

    private fun seconds(file: File, kind: String): Double {
        val output = run("ffmpeg", "-i", file.path, "-map", "0:$kind", "-f", "null", "-")
        val time = Regex("""time=(\d+):(\d+):([\d.]+)""").findAll(output).last().groupValues
        return time[1].toInt() * 3600 + time[2].toInt() * 60 + time[3].toDouble()
    }

    @Test
    fun `a player gets picture and sound of equal length`() {
        val stream = LiveStream(withAudio = true, bitrate = 8_000_000)
        assertNull(stream.file(LiveStream.MASTER))
        feed(stream, withAudio = true, audioLagUs = 80_000)
        val server = StreamServer(InetAddress.getLoopbackAddress(), stream::file)
        server.start()
        val url = server.url(LiveStream.MASTER)
        try {
            val master = get(url)
            assertEquals("*", master.getHeaderField("Access-Control-Allow-Origin"))
            assertEquals("application/x-mpegURL", master.contentType)
            assertContains(
                master.inputStream.reader().readText(),
                Regex("""RESOLUTION=640x360,CODECS="avc1\.\w{6},mp4a\.40\.2""""),
            )

            val copy = File(folder, "copy.mp4")
            // From the oldest segment on, copied without decoding, errors are fatal.
            run(
                "ffmpeg", "-v", "error", "-xerror", "-live_start_index", "0", "-t", "8",
                "-i", url, "-c", "copy", copy.path,
            )
            val errors = run("ffmpeg", "-v", "error", "-xerror", "-i", copy.path, "-f", "null", "-")
            assertEquals("", errors.trim())
            assertTrue(abs(seconds(copy, "v") - 8) < 0.3)
            assertTrue(abs(seconds(copy, "v") - seconds(copy, "a")) < 0.1)
            val volume = run("ffmpeg", "-i", copy.path, "-map", "0:a", "-af", "volumedetect", "-f", "null", "-")
            val loudest = checkNotNull(Regex("""max_volume: ([-\d.]+) dB""").find(volume))
            assertTrue(loudest.groupValues[1].toDouble() > -25, volume)

            assertEquals(404, get(url.replace(LiveStream.MASTER, "../secret.mp4")).responseCode)
            assertEquals(404, get(url.replace(LiveStream.MASTER, "seg999999.m4s")).responseCode)
            val token = url.split("/")[3]
            assertEquals(404, get(url.replace(token, "0".repeat(token.length))).responseCode)
            val head = get(url, "HEAD")
            assertEquals(200, head.responseCode)
            assertEquals(stream.file(LiveStream.MASTER)?.size, head.contentLength)
        } finally {
            server.stop()
        }
        assertFailsWith<ConnectException> { get(url).responseCode }
    }

    @Test
    fun `an IPv6 address stands in brackets`() {
        val server = StreamServer(InetAddress.getByName("::1")) { "text".toByteArray() }
        server.start()
        try {
            assertEquals("text", URI(server.url("a.mp4")).toURL().readText())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `sound joins without gaps between segments`() {
        val stream = LiveStream(withAudio = true, bitrate = 8_000_000)
        feed(stream, withAudio = true)
        val joined = File(folder, "joined.mp4")
        joined.writeBytes(checkNotNull(stream.file(LiveStream.INIT)))
        repeat(stream.segmentsMade) {
            joined.appendBytes(checkNotNull(stream.file("seg%06d.m4s".format(it))))
        }
        val times = run(
            "ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "packet=pts",
            "-of", "csv=p=0", joined.path,
        ).lines().mapNotNull { it.trim(',', ' ').toLongOrNull() }
        assertTrue(times.size > 400)
        assertEquals(setOf(1024L), times.zipWithNext { a, b -> b - a }.toSet())
    }

    @Test
    fun `works without sound`() {
        val stream = LiveStream(withAudio = false, bitrate = 8_000_000)
        feed(stream, withAudio = false)
        assertEquals(19, stream.segmentsMade)
        assertTrue("mp4a" !in stream.file(LiveStream.MASTER)!!.decodeToString())
    }

    @Test
    fun `old segments leave the playlist first and memory later`() {
        val stream = LiveStream(withAudio = false, bitrate = 1)
        stream.setVideoFormat(VideoFormat(2, 2, byteArrayOf(0x67, 66, 0, 30), byteArrayOf(0x68, 1)))
        val picture = byteArrayOf(0, 0, 0, 1, 0x65, 1)
        for (i in 0..100) stream.addVideo(i * 500_000L, picture, key = true)
        val playlist = stream.file(LiveStream.PLAYLIST)!!.decodeToString()
        assertContains(playlist, "#EXT-X-MEDIA-SEQUENCE:60\n")
        assertContains(playlist, "#EXT-X-TARGETDURATION:1\n")
        assertEquals(40, playlist.lines().count { it.startsWith("#EXTINF:0.500000,") })
        assertNull(stream.file("seg000053.m4s"))
        assertTrue(stream.file("seg000054.m4s") != null)
    }

    @Test
    fun `parameter sets move out of the samples`() {
        val data = byteArrayOf(0, 0, 0, 1, 0x67, 1, 0, 0, 1, 0x68, 2, 0, 0, 0, 1, 0x65, 3, 4)
        assertContentEquals(byteArrayOf(0, 0, 0, 3, 0x65, 3, 4), AnnexB.toMp4Sample(data))
        val (sps, pps) = checkNotNull(AnnexB.parameterSets(data))
        assertContentEquals(byteArrayOf(0x67, 1), sps)
        assertContentEquals(byteArrayOf(0x68, 2), pps)
    }

    @Test
    fun `silence fills gaps and surplus is dropped`() {
        val clock = PcmClock(48000, startNs = 0)
        val ms = 1_000_000L
        assertEquals(PcmClock.Action.Pass(0), clock.advance(480, 10 * ms))
        // Nothing arrives for half a second, then sound returns.
        assertEquals(PcmClock.Action.Pass(24000 - 480), clock.advance(0, 500 * ms))
        assertEquals(PcmClock.Action.Pass(0), clock.advance(480, 510 * ms))
        assertEquals(PcmClock.Action.Drop, clock.advance(9600, 520 * ms))
        assertEquals(24480, clock.position)
    }
}
