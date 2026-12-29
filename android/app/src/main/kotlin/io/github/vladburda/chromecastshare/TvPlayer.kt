package io.github.vladburda.chromecastshare

import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManager
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Plays the stream on the connected TV box and notices when somebody ends it there. */
class TvPlayer(
    private val sessions: SessionManager,
    private val session: CastSession,
    private val onEnded: (failed: Boolean) -> Unit,
) {
    private val client: RemoteMediaClient? = session.remoteMediaClient
    private var loaded = false

    private val statusCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            if (!loaded || client?.playerState != MediaStatus.PLAYER_STATE_IDLE) return
            if (client.idleReason == MediaStatus.IDLE_REASON_NONE) return
            onEnded(client.idleReason == MediaStatus.IDLE_REASON_ERROR)
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionEnded(session: CastSession, error: Int) = onEnded(false)
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionStartFailed(session: CastSession, error: Int) = Unit
        override fun onSessionStarted(session: CastSession, sessionId: String) = Unit
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    init {
        sessions.addSessionManagerListener(sessionListener, CastSession::class.java)
        client?.registerCallback(statusCallback)
    }

    /**
     * Returns false when the box refuses the stream.
     *
     * The stream is live, but a Mi Box 4 plays it better when it is announced as BUFFERED and
     * without a title. See docs/architecture.md for the tests.
     */
    suspend fun play(url: String): Boolean {
        val media = MediaInfo.Builder(url)
            .setContentType("application/x-mpegURL")
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setHlsSegmentFormat(HlsSegmentFormat.FMP4)
            .setHlsVideoSegmentFormat(HlsVideoSegmentFormat.FMP4)
            .build()
        val request = MediaLoadRequestData.Builder().setMediaInfo(media).setAutoplay(true).build()
        // A box that is just waking up can refuse at first and accept a moment later.
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_MS)
            if (load(request)) {
                loaded = true
                return true
            }
        }
        return false
    }

    private suspend fun load(request: MediaLoadRequestData): Boolean {
        val pending = (client ?: return false).load(request)
        return suspendCancellableCoroutine { waiting ->
            pending.setResultCallback { result -> if (waiting.isActive) waiting.resume(result.status.isSuccess) }
        }
    }

    /** Closes the player on the TV, unless somebody has already left it with the remote. */
    fun close(quit: Boolean) {
        client?.unregisterCallback(statusCallback)
        sessions.removeSessionManagerListener(sessionListener, CastSession::class.java)
        if (sessions.currentCastSession === session) sessions.endCurrentSession(quit)
    }

    private companion object {
        const val ATTEMPTS = 3
        const val RETRY_MS = 2000L
    }
}
