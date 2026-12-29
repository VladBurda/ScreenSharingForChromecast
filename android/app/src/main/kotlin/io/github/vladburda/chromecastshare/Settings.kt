package io.github.vladburda.chromecastshare

import android.content.Context
import androidx.core.content.edit

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sound: Boolean
        get() = prefs.getBoolean("sound", true)
        set(value) = prefs.edit { putBoolean("sound", value) }

    var mutePhone: Boolean
        get() = prefs.getBoolean("mute_phone", false)
        set(value) = prefs.edit { putBoolean("mute_phone", value) }

    /** The TV box that was used last, so that the next start needs no choice. */
    var lastRoute: String?
        get() = prefs.getString("last_route", null)
        set(value) = prefs.edit { putString("last_route", value) }

    /** The volume to go back to, or null when the phone is not silenced. */
    var volumeBefore: Int?
        get() = prefs.getInt("volume_before", -1).takeIf { it >= 0 }
        set(value) = prefs.edit { putInt("volume_before", value ?: -1) }
}
