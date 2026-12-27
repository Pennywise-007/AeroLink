package com.aerolink.app

import android.app.Application
import com.aerolink.service.AeroLinkController

class AeroLinkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AeroLinkController.get(this)
    }
}
