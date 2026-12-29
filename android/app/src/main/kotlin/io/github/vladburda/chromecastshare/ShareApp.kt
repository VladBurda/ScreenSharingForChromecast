package io.github.vladburda.chromecastshare

import android.app.Application
import com.google.android.material.color.DynamicColors

class ShareApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        PhoneVolume(this).restore() // in case the app was killed while the phone was silenced
    }
}
