package com.clawd.chessbuddy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Servicio en primer plano que mantiene vivas las ventanas flotantes de Clawd. */
class ClawdService : Service() {

    companion object {
        const val ACTION_START = "clawd.start"
        const val ACTION_STOP = "clawd.stop"
        private const val CHANNEL = "clawd"
        @Volatile var running = false
    }

    private var ui: ClawdUi? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Clawd", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this, 0, Intent(this, ClawdService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Clawd está contigo 🦀")
            .setContentText("Toca «Detener» para cerrarlo")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(Notification.Action.Builder(null, "Detener", stop).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)

        if (ui == null) ui = ClawdUi(this)
        ui?.show()
        running = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ui?.destroy(); ui = null
        running = false
        super.onDestroy()
    }
}
