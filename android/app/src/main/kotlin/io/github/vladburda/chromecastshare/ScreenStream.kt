package io.github.vladburda.chromecastshare

import android.media.projection.MediaProjection
import android.util.Log
import io.github.vladburda.chromecastshare.stream.LiveStream
import io.github.vladburda.chromecastshare.stream.StreamServer
import java.net.InetAddress
import kotlinx.coroutines.delay

/** Capture, encoders and HTTP server. Knows nothing about Cast. */
class ScreenStream(
    projection: MediaProjection,
    address: InetAddress,
    sound: Boolean,
    onError: (Exception) -> Unit,
) {
    private val cleanup = ArrayDeque<() -> Unit>()
    private var stream = LiveStream(sound, BITRATE)

    /** False also when sound was wanted but the phone could not capture it. */
    var hasSound = false
        private set

    val url: String

    init {
        try {
            if (sound) startSound(projection, onError)
            val screen = ScreenCapture(projection, stream, BITRATE, onError)
            cleanup.addFirst(screen::stop)
            val server = StreamServer(address, stream::file)
            cleanup.addFirst(server::stop)
            server.start()
            screen.start()
            url = server.url(LiveStream.MASTER)
        } catch (err: Exception) {
            stop()
            throw err
        }
    }

    private fun startSound(projection: MediaProjection, onError: (Exception) -> Unit) {
        try {
            val capture = SoundCapture(projection, stream, onError)
            cleanup.addFirst(capture::stop)
            capture.start()
            hasSound = true
        } catch (err: Exception) {
            Log.w("ScreenStream", "Sharing without sound", err)
            stop()
            stream = LiveStream(withAudio = false, BITRATE)
        }
    }

    /** Waits until there is enough for a player to start. Returns false if that takes too long. */
    suspend fun awaitReady(): Boolean {
        repeat((READY_TIMEOUT_MS / POLL_MS).toInt()) {
            if (stream.segmentsMade >= LiveStream.READY_SEGMENTS) return true
            delay(POLL_MS)
        }
        return false
    }

    fun stop() {
        while (cleanup.isNotEmpty()) {
            try {
                cleanup.removeFirst()()
            } catch (err: Exception) {
                Log.w("ScreenStream", "Cleanup step failed", err)
            }
        }
    }

    private companion object {
        const val BITRATE = 8_000_000
        const val POLL_MS = 100L
        const val READY_TIMEOUT_MS = 15_000L
    }
}
