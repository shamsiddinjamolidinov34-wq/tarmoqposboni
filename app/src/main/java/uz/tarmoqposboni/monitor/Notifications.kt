package uz.tarmoqposboni.monitor

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import uz.tarmoqposboni.R
import uz.tarmoqposboni.ui.MainActivity

object Notifications {
    const val STATUS = "status"
    private const val ALERTS = "alerts"
    private const val TRAFFIC = "traffic"
    const val STATUS_ID = 1
    const val VPN_ID = 2
    const val ALERT_ID = 3
    private const val TRAFFIC_ID = 4

    fun createChannels(c: Context) {
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(STATUS, c.getString(R.string.ch_status), NotificationManager.IMPORTANCE_LOW),
        )
        val alerts = NotificationChannel(ALERTS, c.getString(R.string.ch_alerts), NotificationManager.IMPORTANCE_HIGH)
        // Tovush va tebranishni ilova sozlamalari boshqaradi.
        alerts.setSound(null, null)
        alerts.enableVibration(false)
        manager.createNotificationChannel(alerts)
        manager.createNotificationChannel(
            NotificationChannel(TRAFFIC, c.getString(R.string.ch_traffic), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun openApp(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 0, Intent(c, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Android 10 dan boshlab internet paneli, oldingilarida sozlamalar. */
    fun internetSettings(): Intent = Intent(
        if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY
        else Settings.ACTION_WIRELESS_SETTINGS,
    )

    fun status(c: Context, text: String): Notification {
        val stop = PendingIntent.getService(
            c, 1, Intent(c, MonitorService::class.java).setAction(MonitorService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(c, STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(text)
            .setContentText(c.getString(R.string.app_name))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(c))
            .addAction(0, c.getString(R.string.stop), stop)
            .build()
    }

    fun outage(c: Context) {
        val settings = PendingIntent.getActivity(c, 2, internetSettings(), PendingIntent.FLAG_IMMUTABLE)
        post(
            c, ALERT_ID,
            NotificationCompat.Builder(c, ALERTS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(c.getString(R.string.alert_title))
                .setContentText(c.getString(R.string.alert_text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(c.getString(R.string.alert_text)))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openApp(c))
                .addAction(0, c.getString(R.string.internet_settings), settings)
                .build(),
        )
    }

    fun traffic(c: Context, text: String) = post(
        c, TRAFFIC_ID,
        NotificationCompat.Builder(c, TRAFFIC)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(c))
            .build(),
    )

    fun cancel(c: Context, id: Int) = c.getSystemService(NotificationManager::class.java).cancel(id)

    private fun post(c: Context, id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        c.getSystemService(NotificationManager::class.java).notify(id, notification)
    }
}
