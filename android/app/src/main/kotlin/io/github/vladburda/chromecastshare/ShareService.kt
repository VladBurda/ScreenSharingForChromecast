package io.github.vladburda.chromecastshare

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.activity.result.ActivityResult
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.cast.framework.CastContext
import java.net.DatagramSocket
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One sharing session: capture, serve, cast, and clean up afterwards. */
class ShareService : LifecycleService() {
    private val cleanup = ArrayDeque<() -> Unit>()
    private var message: String? = null
    private var endedOnTv = false
    private var ending = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val consent = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_CONSENT, ActivityResult::class.java) }
        if (intent?.action == ACTION_STOP || consent?.data == null) {
            end(null)
        } else if (cleanup.isEmpty()) {
            begin(consent)
        }
        return START_NOT_STICKY
    }

    private fun begin(consent: ActivityResult) {
        ShareState.set(ShareState.Starting)
        try {
            // Android demands this before the projection may be used.
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
            cleanup.addFirst { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            val projection = checkNotNull(
                getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(consent.resultCode, checkNotNull(consent.data)),
            )
            cleanup.addFirst(projection::stop)
            projection.registerCallback(
                object : MediaProjection.Callback() {
                    // The chip in the status bar, the lock screen, or another recorder.
                    override fun onStop() = end(null)
                },
                Handler(Looper.getMainLooper()),
            )
            keepAwake()
            lifecycleScope.launch {
                try {
                    share(projection)
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Exception) {
                    fail(err)
                }
            }
        } catch (err: Exception) {
            fail(err)
        }
    }

    private suspend fun share(projection: MediaProjection) {
        val sessions = CastContext.getSharedInstance()?.sessionManager
        val session = sessions?.currentCastSession
        val box = session?.castDevice ?: return end(getString(R.string.error_no_tv))
        val player = TvPlayer(sessions, session) { failed ->
            endedOnTv = !failed
            end(getString(if (failed) R.string.error_refused else R.string.stopped_on_tv))
        }
        cleanup.addFirst { player.close(quit = !endedOnTv) }

        val settings = Settings(this)
        val wantSound = settings.sound && hasPermission(Manifest.permission.RECORD_AUDIO)
        val address = withContext(Dispatchers.IO) { localAddressFor(checkNotNull(box.inetAddress)) }
        val stream = ScreenStream(projection, address, wantSound, ::failFromThread)
        cleanup.addFirst(stream::stop)
        check(stream.awaitReady()) { getString(R.string.error_capture) }
        if (!player.play(stream.url)) return end(getString(R.string.error_refused))
        if (stream.hasSound && settings.mutePhone) {
            val volume = PhoneVolume(this)
            cleanup.addFirst(volume::restore)
            volume.silence()
        }
        ShareState.set(ShareState.Live(box.friendlyName, stream.hasSound))
    }

    /** The address of this phone on the network that leads to the TV box. */
    private fun localAddressFor(box: InetAddress): InetAddress = DatagramSocket().use {
        it.connect(box, 9) // UDP: picks a route, sends nothing
        it.localAddress
    }

    private fun hasPermission(name: String) =
        ContextCompat.checkSelfPermission(this, name) == PackageManager.PERMISSION_GRANTED

    /** Newer Android versions end the projection when the screen locks, so keep it on. */
    @Suppress("DEPRECATION") // the replacement needs a visible window
    private fun keepAwake() {
        val screen = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "chromecast-share:screen")
        screen.acquire(MAX_SESSION_MS)
        cleanup.addFirst { if (screen.isHeld) screen.release() }
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "chromecast-share:wifi")
        wifi.acquire()
        cleanup.addFirst(wifi::release)
    }

    private fun failFromThread(err: Exception) {
        ContextCompat.getMainExecutor(this).execute { fail(err) }
    }

    private fun fail(err: Exception) {
        Log.e(TAG, "Sharing failed", err)
        end(err.message ?: err.javaClass.simpleName)
    }

    private fun end(reason: String?) {
        if (ending) return
        ending = true
        message = reason
        stopSelf()
    }

    override fun onDestroy() {
        ending = true
        super.onDestroy() // cancels share()
        while (cleanup.isNotEmpty()) {
            try {
                cleanup.removeFirst()()
            } catch (err: Exception) {
                Log.w(TAG, "Cleanup step failed", err)
            }
        }
        ShareState.set(ShareState.Idle(message))
    }

    private fun notification() = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_cast)
        .setContentTitle(getString(R.string.notification))
        .setOngoing(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .addAction(
            0, getString(R.string.stop),
            PendingIntent.getService(this, 0, stopIntent(this), PendingIntent.FLAG_IMMUTABLE),
        )
        .also {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
        .build()

    companion object {
        private const val TAG = "ShareService"
        private const val CHANNEL = "sharing"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CONSENT = "consent"
        private const val MAX_SESSION_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context, consent: ActivityResult) = ContextCompat.startForegroundService(
            context, Intent(context, ShareService::class.java).putExtra(EXTRA_CONSENT, consent),
        )

        fun stop(context: Context) {
            context.stopService(Intent(context, ShareService::class.java))
        }

        private fun stopIntent(context: Context) =
            Intent(context, ShareService::class.java).setAction(ACTION_STOP)
    }
}
