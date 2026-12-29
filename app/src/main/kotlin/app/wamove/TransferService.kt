package app.wamove

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps the app and Wi-Fi awake while a transfer runs. The transfer itself is in [Sending] and [Receiving]. */
class TransferService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, ID, notification(this, text ?: getString(R.string.app_name), percent), type)
        // The transfer can be over before Android got around to starting this service.
        if (text == null) {
            stopSelf()
            return
        }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wamove:transfer")
            .apply { acquire(MAX_HOURS * 3_600_000L) }
        @Suppress("DEPRECATION") // The newer mode is for games and calls and needs the screen on.
        wifi = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wamove:transfer").apply { acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_NOT_STICKY

    override fun onDestroy() {
        running = null
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "transfer"
        private const val MAX_HOURS = 24
        private val main = Handler(Looper.getMainLooper())

        // Main thread only.
        private var running: TransferService? = null
        private var text: String? = null
        private var percent: Int? = null

        /** Must be called while the app is on screen. */
        fun start(context: Context, line: String) {
            main.post {
                text = line
                percent = null
                if (running == null) ContextCompat.startForegroundService(context, Intent(context, TransferService::class.java))
            }
        }

        fun show(line: String, progress: Int?) {
            main.post {
                val service = running
                if (text != null && (text != line || percent != progress)) {
                    text = line
                    percent = progress
                    service?.getSystemService(NotificationManager::class.java)?.notify(ID, notification(service, line, progress))
                }
            }
        }

        fun stop() {
            main.post {
                text = null
                running?.stopSelf()
            }
        }

        private fun notification(context: Context, line: String, progress: Int?): Notification {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_transfer), NotificationManager.IMPORTANCE_LOW),
            )
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(line)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .apply { if (progress != null) setProgress(100, progress, false) }
                .build()
        }
    }
}
