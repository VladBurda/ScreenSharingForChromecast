package io.github.vladburda.chromecastshare

import android.content.Context
import android.media.AudioManager
import android.util.Log

/** Silences the media sound of the phone, which would otherwise play seconds before the TV. */
class PhoneVolume(context: Context) {
    private val settings = Settings(context)
    private val audio = context.getSystemService(AudioManager::class.java)

    fun silence() {
        if (settings.volumeBefore != null) return
        settings.volumeBefore = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        set(0)
    }

    fun restore() {
        set(settings.volumeBefore ?: return)
        settings.volumeBefore = null
    }

    private fun set(volume: Int) {
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
        } catch (err: SecurityException) { // "Do not disturb" can forbid it
            Log.w("PhoneVolume", "Could not change the volume", err)
        }
    }
}
