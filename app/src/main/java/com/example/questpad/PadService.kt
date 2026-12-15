package com.example.questpad

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

class PadService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("pad", "QuestPad", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "pad")
            .setContentTitle("QuestPad работает")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        Engine.init(applicationContext)
        Engine.start()
        return START_STICKY
    }

    override fun onDestroy() { Engine.stop(); super.onDestroy() }
}
