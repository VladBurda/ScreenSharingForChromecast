package io.github.vladburda.chromecastshare

import android.Manifest
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The real capture and encoders of Android, with this test in the place of the TV box.
 *
 * It leaves a recording behind, and .github/scripts/android-capture-test.sh checks with ffmpeg
 * that it shows the green screen and contains the tone.
 */
@RunWith(AndroidJUnit4::class)
class CaptureTest {
    @get:Rule
    val permission: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String): String {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.reader().readText() }
    }

    @Test
    fun aStillScreenGivesASteadyStreamWithSound() {
        shell("appops set ${context.packageName} PROJECT_MEDIA allow") // skips the consent dialog
        context.startActivity(
            Intent(context, CaptureTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val stream = CaptureTestService.started.get(60, TimeUnit.SECONDS)
        Thread.sleep(12_000)
        assertTrue("sound", stream.hasSound)

        val folder = stream.url.substringBeforeLast('/')
        val playlist = URL("$folder/live.m3u8").readText()
        val segments = playlist.lines().filter { it.endsWith(".m4s") }
        val seconds = playlist.lines().filter { it.startsWith("#EXTINF:") }
            .map { it.removePrefix("#EXTINF:").removeSuffix(",").toDouble() }
        val file = File(context.filesDir, "capture.mp4")
        file.writeBytes(URL("$folder/init.mp4").readBytes())
        segments.forEach { file.appendBytes(URL("$folder/$it").readBytes()) }
        val report = "${seconds.sum()} s in ${seconds.size} segments: $seconds"
        assertTrue(report, seconds.sum() > 6)
        assertTrue(report, seconds.average() < 1)

        val tracks = MediaExtractor().run {
            setDataSource(file.path)
            (0 until trackCount).map { getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
                .also { release() }
        }
        assertEquals(listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_AUDIO_AAC), tracks)

        context.stopService(Intent(context, CaptureTestService::class.java))
    }
}
