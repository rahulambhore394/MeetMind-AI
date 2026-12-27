package com.developer_rahul.meetmind_ai

import android.app.Application
import android.util.Log
import com.developer_rahul.meetmind_ai.core.di.AppContainer
import io.livekit.android.LiveKit

class MeetMindApplication : Application() {

    lateinit var container: AppContainer

    override fun onCreate() {
        super.onCreate()
        instance = this

        try {
            System.loadLibrary("lkjingle_peerconnection_so")
        } catch (t: Throwable) {
            Log.w("MeetMindApp", "Could not pre-load lkjingle_peerconnection_so directly: ${t.message}")
        }

        try {
            LiveKit.init(this)
            Log.i("MeetMindApp", "LiveKit WebRTC successfully initialized")
        } catch (t: Throwable) {
            Log.e("MeetMindApp", "Failed to initialize LiveKit WebRTC engine", t)
        }

        container = AppContainer(this)
        com.developer_rahul.meetmind_ai.core.notifications.MeetMindNotificationManager.initNotificationChannels(this)
    }

    companion object {
        lateinit var instance: MeetMindApplication
            private set
    }
}
