package com.akowd.muezzin

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.graphics.BitmapFactory
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL


/**
 * Admin adhan update: the admin can change the adhan itself.
 * adhan.json beside the app page carries {version,name,url}; the app
 * checks it on open and in the background, downloads a newer adhan
 * once into filesDir and plays it from then on (scheduled adhan
 * included, online or offline). The bundled adhan stays the fallback.
 */
object AdhanUpdate {
    private const val FEED_URL =
        "https://akowdnet-beep.github.io/almuezzin-asaad/adhan.json"
    private const val PREFS = "adhan_update"
    const val FILE_NAME = "adhan_custom.mp3"

    fun customFile(context: Context): File? {
        val f = File(context.filesDir, FILE_NAME)
        return if (f.exists() && f.length() > 10240) f else null
    }

    fun checkAsync(context: Context) {
        val appContext = context.applicationContext
        Thread {
            try { check(appContext) } catch (e: Exception) { }
        }.start()
    }

    fun check(context: Context) {
        val text = fetchText(FEED_URL + "?t=" + System.currentTimeMillis())
            ?: return
        val d = try { JSONObject(text) } catch (e: Exception) { return }
        val version = d.optString("version")
        val url = d.optString("url")
        if (version.isEmpty() || url.isEmpty()) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getString("version", "") == version &&
            customFile(context) != null) return
        val fileUrl = try {
            URL(URL(FEED_URL), url).toString()
        } catch (e: Exception) { return }
        val sep = if (fileUrl.contains("?")) "&" else "?"
        val tmp = File(context.filesDir, FILE_NAME + ".tmp")
        var total = 0L
        val conn = (URL(fileUrl + sep + "v=" + version)
            .openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            useCaches = false
        }
        try {
            if (conn.responseCode !in 200..299) return
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 30L * 1024 * 1024) return
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (total <= 10240) { try { tmp.delete() } catch (e: Exception) { }; return }
        val dest = File(context.filesDir, FILE_NAME)
        try { if (dest.exists()) dest.delete() } catch (e: Exception) { }
        if (!tmp.renameTo(dest)) {
            try { tmp.copyTo(dest, overwrite = true); tmp.delete() }
            catch (e: Exception) { return }
        }
        prefs.edit()
            .putString("version", version)
            .putString("name", d.optString("name"))
            .apply()
    }

    private fun fetchText(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            useCaches = false
        }
        return try {
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }
}

class AdhanReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra("name") ?: "الصلاة"
        val svc = Intent(context, AdhanService::class.java).putExtra("name", name)
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc)
            else context.startService(svc)
        } catch (e: Exception) {
            // Never lose the adhan silently: if a device ever refuses the
            // foreground-service start from the background, raise a
            // full-screen notification that opens the app, which then
            // starts the adhan service itself (see MainActivity).
            try {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                    as NotificationManager
                // Fallback that still SOUNDS the full adhan: a dedicated
                // channel whose sound is the adhan file itself (alarm
                // stream), plus full-screen intent to open the app.
                val adhanUri = Uri.parse(
                    "android.resource://" + context.packageName + "/" + R.raw.adhan)
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.createNotificationChannel(NotificationChannel(
                        "adhan_sound", "الأذان", NotificationManager.IMPORTANCE_HIGH).apply {
                        setSound(adhanUri, AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                        enableVibration(true)
                    })
                }
                val openPi = PendingIntent.getActivity(
                    context, 95,
                    Intent(context, MainActivity::class.java)
                        .putExtra("adhanName", name)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val notif = Notification.Builder(context, "adhan_sound")
                    .setContentTitle("حان وقت صلاة $name")
                    .setContentText("الأذان بصوت المؤذن اسعد السر رحمه الله")
                    .setSmallIcon(R.drawable.ic_stat_asaad)
                    .setLargeIcon(BitmapFactory.decodeResource(
                        context.resources, R.drawable.ic_notif_asaad))
                    .setColor(0xFF1E6B4A.toInt())
                    .setContentIntent(openPi)
                    .setFullScreenIntent(openPi, true)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true)
                    .setSound(adhanUri)
                    .setVibrate(longArrayOf(0, 400, 200, 400))
                    .build()
                nm.notify(2, notif)
            } catch (e2: Exception) { }
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra("name") ?: "الصلاة"
        val mins = intent.getIntExtra("mins", 0)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                "reminder", "تنبيه قبل الأذان", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
            })
        }
        val openPi = PendingIntent.getActivity(context, 97,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(context, "reminder")
            .setContentTitle("اقترب وقت صلاة $name")
            .setContentText("بعد $mins دقائق يؤذَّن لصلاة $name بصوت المؤذن اسعد السر رحمه الله")
            .setSmallIcon(R.drawable.ic_stat_asaad)
            .setLargeIcon(BitmapFactory.decodeResource(context.resources, R.drawable.ic_notif_asaad))
            .setColor(0xFF1E6B4A.toInt())
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setVibrate(longArrayOf(0, 250, 150, 250))
            .build()
        try { nm.notify((System.currentTimeMillis() / 1000).toInt(), notif) }
        catch (e: Exception) { }
    }
}

/** Beautiful adhkar reminder: morning / evening / sleep. Tapping it opens
 *  the app straight on that adhkar set. */
class AdhkarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra("kind") ?: "morning"
        val (title, body) = when (kind) {
            "evening" -> "🌇 أذكار المساء" to
                "أمسينا وأمسى الملك لله… حصّن نفسك بأذكار المساء، اضغط لقراءتها"
            "sleep" -> "🌙 أذكار النوم" to
                "باسمك اللهم أموت وأحيا… اختم يومك بأذكار النوم، اضغط لقراءتها"
            else -> "🌅 أذكار الصباح" to
                "أصبحنا وأصبح الملك لله… ابدأ يومك بأذكار الصباح، اضغط لقراءتها"
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                "adhkar", "تنبيهات الأذكار", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "أذكار الصباح والمساء والنوم"
                enableVibration(true)
            })
        }
        val openPi = PendingIntent.getActivity(context, 93,
            Intent(context, MainActivity::class.java)
                .putExtra("adhkarKind", kind)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(context, "adhkar")
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSmallIcon(R.drawable.ic_stat_asaad)
            .setLargeIcon(BitmapFactory.decodeResource(
                context.resources, R.drawable.ic_notif_asaad))
            .setColor(0xFF1E6B4A.toInt())
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION))
            .setVibrate(longArrayOf(0, 250, 150, 250))
            .build()
        try { nm.notify(5000 + kind.hashCode().mod(1000), notif) }
        catch (e: Exception) { }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AdminNotifications.schedulePeriodic(context)
        val json = context.getSharedPreferences("adhan", Context.MODE_PRIVATE)
            .getString("list", null) ?: return
        Scheduler.scheduleAll(context, json)
    }
}

class AdhanService : Service() {
    private var player: MediaPlayer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val name = intent?.getStringExtra("name") ?: "الصلاة"
        if (intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                "adhan", "الأذان", NotificationManager.IMPORTANCE_HIGH))
        }
        val stopIntent = Intent(this, AdhanService::class.java).setAction("STOP")
        val stopPi = PendingIntent.getService(this, 99, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val openPi = PendingIntent.getActivity(this, 98,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = Notification.Builder(this, "adhan")
            .setContentTitle("حان وقت صلاة $name")
            .setContentText("الأذان بصوت المؤذن اسعد السر رحمه الله")
            .setSmallIcon(R.drawable.ic_stat_asaad)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.ic_notif_asaad))
            .setColor(0xFF1E6B4A.toInt())
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null, "إيقاف الأذان", stopPi).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, notif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muezzin:adhan")
        wakeLock?.acquire(5 * 60 * 1000L)

        fun playWith(source: (MediaPlayer) -> Unit): Boolean {
            return try {
                player = MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
                    source(this)
                    setOnCompletionListener { stopSelf() }
                    prepare()
                    start()
                }
                true
            } catch (e: Exception) {
                try { player?.release() } catch (x: Exception) { }
                player = null
                false
            }
        }
        // The admin-updated adhan if downloaded, else the bundled one;
        // a broken custom file never loses the adhan.
        val custom = AdhanUpdate.customFile(this)
        val played = (custom != null && playWith { it.setDataSource(custom.absolutePath) }) ||
            playWith {
                val afd = assets.openFd("adhan.mp3")
                it.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
            }
        if (!played) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { player?.stop() } catch (e: Exception) { }
        player?.release(); player = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { }
        super.onDestroy()
    }
}
