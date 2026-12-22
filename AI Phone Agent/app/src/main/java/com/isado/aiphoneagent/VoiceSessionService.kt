package com.isado.aiphoneagent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/** Visible, user-started foreground service for a voice session. */
class VoiceSessionService : Service() {
    companion object {
        const val ACTION_START = "com.isado.aiphoneagent.voice.START"
        const val ACTION_STOP = "com.isado.aiphoneagent.voice.STOP"
        private const val CHANNEL_ID = "prometheus_voice_session"
        private const val NOTIFICATION_ID = 4201
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Голосова сесія ПРОМЕТЕЯ",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Видимий індикатор активної голосової сесії."
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ПРОМЕТЕЙ: голосова сесія")
            .setContentText("Сесія активна. Заверши її в застосунку, щоб вимкнути мікрофон.")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null
}
