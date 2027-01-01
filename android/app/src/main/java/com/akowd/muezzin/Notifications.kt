package com.akowd.muezzin

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Admin notifications (occasions / app updates), like the TikTok counter:
 * the admin publishes notifications.json beside the app page, the app
 * checks it on open and in the background every few hours, and a new
 * item raises a system notification. Tapping a notification that has a
 * link opens that link directly (e.g. the Google Play update page);
 * without a link it opens the app on the bell list.
 */
object AdminNotifications {
    private const val FEED_URL =
        "https://akowdnet-beep.github.io/almuezzin-asaad/notifications.json"
    private const val PREFS = "admin_notifications"
    private const val CHANNEL = "admin_news"
    private const val REQ_PERIODIC = 9101

    fun schedulePeriodic(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                context, REQ_PERIODIC,
                Intent(context, AdminNotificationReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setInexactRepeating(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + 15 * 60 * 1000L,
                6 * 60 * 60 * 1000L,
                pi
            )
        } catch (e: Exception) { }
    }

    /** Fetch the feed on a background thread and notify about new items. */
    fun checkAsync(context: Context) {
        val appContext = context.applicationContext
        Thread {
            try { check(appContext) } catch (e: Exception) { }
        }.start()
    }

    fun check(context: Context) {
        val text = fetch() ?: return
        val list: JSONArray = try {
            val trimmed = text.trim()
            if (trimmed.startsWith("[")) JSONArray(trimmed)
            else JSONObject(trimmed).optJSONArray("notifications") ?: return
        } catch (e: Exception) { return }

        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = HashSet<String>()
        try {
            val arr = JSONArray(prefs.getString("seen_ids", "[]"))
            for (i in 0 until arr.length()) seen.add(arr.optString(i))
        } catch (e: Exception) { }

        val fresh = mutableListOf<JSONObject>()
        val allIds = mutableListOf<String>()
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isEmpty()) continue
            allIds.add(id)
            if (!seen.contains(id)) fresh.add(item)
        }
        // Notify about the newest few only, never a flood.
        fresh.take(3).forEach { post(context, it) }
        try {
            prefs.edit()
                .putString("seen_ids", JSONArray(allIds.take(300)).toString())
                .apply()
        } catch (e: Exception) { }
    }

    private fun fetch(): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(FEED_URL + "?t=" + System.currentTimeMillis())
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.useCaches = false
            conn.setRequestProperty("Cache-Control", "no-cache")
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
        } catch (e: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (e: Exception) { }
        }
    }

    private fun post(context: Context, item: JSONObject) {
        val id = item.optString("id")
        val title = item.optString("title").ifEmpty { "المؤذن اسعد" }
        val body = item.optString("body")
        val url = item.optString("url")
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL, "إشعارات المؤذن اسعد",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "المناسبات وتحديثات التطبيق"
                    enableVibration(true)
                }
            )
        }
        val tapIntent = if (url.startsWith("http://") || url.startsWith("https://")) {
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(context, MainActivity::class.java)
                .putExtra("openNotifications", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context, 9200 + (id.hashCode().mod(500)),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(context, CHANNEL)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSmallIcon(R.drawable.ic_stat_asaad)
            .setLargeIcon(
                BitmapFactory.decodeResource(
                    context.resources, R.drawable.ic_notif_asaad
                )
            )
            .setColor(0xFF0B3D91.toInt())
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setVibrate(longArrayOf(0, 250, 150, 250))
            .build()
        try { nm.notify(9200 + id.hashCode().mod(500), notif) }
        catch (e: Exception) { }
    }
}

class AdminNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                AdminNotifications.check(context.applicationContext)
                AdhanUpdate.check(context.applicationContext)
            }
            catch (e: Exception) { }
            finally { try { pending.finish() } catch (e: Exception) { } }
        }.start()
    }
}
