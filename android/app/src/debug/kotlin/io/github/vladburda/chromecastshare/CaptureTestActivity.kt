package io.github.vladburda.chromecastshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.View
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** Shows a green screen that never changes, plays a tone, and shares both without a TV box. */
class CaptureTestActivity : AppCompatActivity() {
    private val askConsent = registerForActivityResult(StartActivityForResult()) { result ->
        startForegroundService(Intent(this, CaptureTestService::class.java).putExtra("consent", result))
    }
    private lateinit var tone: AudioTrack

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(View(this).apply { setBackgroundColor(Color.GREEN) })
        playTone()
        askConsent.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    private fun playTone() {
        val samples = ShortArray(RATE) { (12_000 * sin(2 * PI * 1000 * it / RATE)).toInt().toShort() }
        tone = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build()
        tone.write(samples, 0, samples.size)
        tone.setLoopPoints(0, samples.size, -1)
        tone.play()
    }

    override fun onDestroy() {
        tone.release()
        super.onDestroy()
    }

    private companion object {
        const val RATE = 48_000
    }
}

class CaptureTestService : Service() {
    private var stream: ScreenStream? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("test", "Test", NotificationManager.IMPORTANCE_LOW))
        startForeground(
            1, Notification.Builder(this, "test").setSmallIcon(R.drawable.ic_cast).build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
        )
        val consent = checkNotNull(IntentCompat.getParcelableExtra(intent, "consent", ActivityResult::class.java))
        val projection = checkNotNull(
            getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(consent.resultCode, checkNotNull(consent.data)),
        )
        projection.registerCallback(object : MediaProjection.Callback() {}, Handler(Looper.getMainLooper()))
        thread { // a server may not be opened on the main thread
            try {
                stream = ScreenStream(projection, InetAddress.getLoopbackAddress(), sound = true) {
                    started.completeExceptionally(it)
                }.also(started::complete)
            } catch (err: Exception) {
                started.completeExceptionally(err)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stream?.stop()
        super.onDestroy()
    }

    companion object {
        val started = CompletableFuture<ScreenStream>()
    }
}
