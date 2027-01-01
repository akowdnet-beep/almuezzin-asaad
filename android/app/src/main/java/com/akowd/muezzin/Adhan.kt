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

        try {
            val afd = assets.openFd("adhan.mp3")
            player = MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                setOnCompletionListener { stopSelf() }
                prepare()
                start()
            }
            afd.close()
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { player?.stop() } catch (e: Exception) { }
        player?.release(); player = null
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { }
        super.onDestroy()
    }
}
