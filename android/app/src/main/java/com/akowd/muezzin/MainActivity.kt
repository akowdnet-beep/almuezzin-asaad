package com.akowd.muezzin

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.os.PowerManager
import android.view.View
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.Locale
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var pendingLocation = false
    private var pendingExactAlarm = false
    private var batteryGuidancePending = false
    private var batteryGuidanceQueued = false
    private var batteryGuidanceAttempts = 0
    // Bottom system-bar inset (dp), remembered natively: the insets
    // callback usually fires before the page exists, so injecting
    // --safe-bottom right then is silently lost and the bottom menu
    // ends up under the phone buttons. Store it and (re)apply it once
    // the page has finished loading, and on every later insets change.
    private var safeBottomDp = 0
    private var pageFinished = false
    private var locationListener: LocationListener? = null
    private val handler = Handler(Looper.getMainLooper())

    inner class Bridge {
        @JavascriptInterface
        fun schedule(json: String) {
            val prefs = getSharedPreferences("adhan", Context.MODE_PRIVATE)
            prefs.edit().putString("list", json).apply()
            Scheduler.scheduleAll(this@MainActivity, json)
        }

        /** Status/navigation bars follow the chosen theme (incl. night). */
        @JavascriptInterface
        fun setBars(hex: String, lightBars: Boolean) {
            runOnUiThread {
                try {
                    // Bars stay transparent; the root behind them carries
                    // the theme colour, and insets padding keeps the page
                    // itself clear of the status/navigation bars.
                    val barColor = Color.parseColor(hex)
                    if (::root.isInitialized) root.setBackgroundColor(barColor)
                    // Bottom phone-control bar gets exactly the top bar colour.
                    window.statusBarColor = barColor
                    window.navigationBarColor = barColor
                    if (Build.VERSION.SDK_INT >= 29) {
                        window.isStatusBarContrastEnforced = false
                        window.isNavigationBarContrastEnforced = false
                    }
                    val ctrl = WindowInsetsControllerCompat(window, window.decorView)
                    ctrl.isAppearanceLightStatusBars = lightBars
                    ctrl.isAppearanceLightNavigationBars = lightBars
                } catch (e: Exception) { }
            }
        }

        /** Native location: WebView geolocation on file:// is unreliable. */
        @JavascriptInterface
        fun requestLocation() {
            runOnUiThread { startLocation() }
        }

        @JavascriptInterface
        fun hasLocationPermission(): Boolean = this@MainActivity.hasLocationPermission()

        /** Page decided not to auto-locate; exact-alarm settings may open now. */
        @JavascriptInterface
        fun maybeExactAlarm() {
            runOnUiThread { releaseExactAlarm() }
        }

        /** True when the system already lets the app use the battery
         *  without restrictions, so no guidance is ever shown. */
        @JavascriptInterface
        fun isBatteryUnrestricted(): Boolean = this@MainActivity.isBatteryUnrestricted()

        /** Guidance actually reached the screen (it may first have
         *  queued behind the location notice): only now is it the
         *  once-only shown alert. */
        @JavascriptInterface
        fun batteryGuidanceShown() {
            getSharedPreferences("muezzin", Context.MODE_PRIVATE).edit()
                .putBoolean("battery_guidance_shown_once", true).apply()
        }

        /** User tapped «موافق»: guidance is done forever (shown once
         *  only, on first open after install), so anything held behind
         *  it (exact-alarm settings) may proceed. */
        @JavascriptInterface
        fun batteryGuidanceDone() {
            runOnUiThread { finishBatteryGuidance() }
        }

        /** Bell list link (e.g. Play update page) opens directly. */
        @JavascriptInterface
        fun openUrl(url: String) {
            runOnUiThread {
                try {
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                } catch (e: Exception) { }
            }
        }

        /** Check the admin notifications feed now (system notification
         *  for anything new, like the TikTok counter). */
        @JavascriptInterface
        fun checkAdminNotifications() {
            AdminNotifications.checkAsync(this@MainActivity)
        }

        /** Check for an admin-updated adhan now and download it. */
        @JavascriptInterface
        fun checkAdhanUpdate() {
            AdhanUpdate.checkAsync(this@MainActivity)
        }
    }

    /** Full-screen fallback from AdhanReceiver: the activity is visible
     *  now, so starting the adhan foreground service is always allowed. */
    private fun startAdhanIfRequested(intent: Intent?) {
        val name = intent?.getStringExtra("adhanName") ?: return
        val svc = Intent(this, AdhanService::class.java).putExtra("name", name)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc)
            else startService(svc)
        } catch (e: Exception) { }
    }

    private var pendingAdhkar: String? = null

    private fun openAdhkarIfRequested(intent: Intent?) {
        val kind = intent?.getStringExtra("adhkarKind") ?: return
        pendingAdhkar = kind
        if (::web.isInitialized) {
            web.evaluateJavascript(
                "window.openAdhkar&&window.openAdhkar(" +
                    JSONObject.quote(kind) + ")", null)
        }
    }

    private var pendingNotifications = false

    private fun openNotificationsIfRequested(intent: Intent?) {
        if (intent?.getBooleanExtra("openNotifications", false) != true) return
        pendingNotifications = true
        if (::web.isInitialized && pageFinished) {
            web.evaluateJavascript(
                "window.openNotifications&&window.openNotifications()", null)
            pendingNotifications = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startAdhanIfRequested(intent)
        openAdhkarIfRequested(intent)
        openNotificationsIfRequested(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startAdhanIfRequested(intent)
        // targetSdk 35 draws edge-to-edge: the page used to run under the
        // battery/network status bar because env(safe-area-inset-top) is
        // not delivered to this WebView. Take the real system-bar insets
        // natively and pad the root, so nothing overlaps the top bar.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = Color.parseColor("#f8f2e2")
        window.navigationBarColor = Color.parseColor("#f8f2e2")
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        ctrl.isAppearanceLightStatusBars = true
        ctrl.isAppearanceLightNavigationBars = true

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.setGeolocationEnabled(true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                // The document exists now: push the stored bottom inset
                // (the early insets injection was lost), and ask for a
                // fresh insets pass in case the bars changed meanwhile.
                pageFinished = true
                applySafeBottom()
                if (::root.isInitialized) ViewCompat.requestApplyInsets(root)
                handler.postDelayed({ applySafeBottom() }, 350)
                pendingAdhkar?.let { kind ->
                    view?.evaluateJavascript(
                        "window.openAdhkar&&window.openAdhkar(" +
                            JSONObject.quote(kind) + ")", null)
                }
                if (pendingNotifications) {
                    pendingNotifications = false
                    view?.evaluateJavascript(
                        "window.openNotifications&&window.openNotifications()", null)
                }
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String, callback: GeolocationPermissions.Callback
            ) {
                val granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED
                callback.invoke(origin, granted, false)
            }

            // Elegant popup: message only, never the page address.
            override fun onJsAlert(
                view: WebView, url: String, message: String, result: JsResult
            ): Boolean {
                AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("المؤذن اسعد")
                    .setMessage(message)
                    .setPositiveButton("موافق") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(
                view: WebView, url: String, message: String, result: JsResult
            ): Boolean {
                AlertDialog.Builder(this@MainActivity, android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle("المؤذن اسعد")
                    .setMessage(message)
                    .setPositiveButton("موافق") { _, _ -> result.confirm() }
                    .setNegativeButton("إلغاء") { _, _ -> result.cancel() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor("#f8f2e2"))
        root.addView(web, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Pad the TOP only. Padding the bottom too left a big blank band
        // under the bottom-menu labels (the page ended above the phone
        // buttons and the root colour showed below the menu). Instead the
        // page runs to the real bottom edge and receives the bottom inset
        // as --safe-bottom, so the menu itself absorbs exactly the safe
        // area and nothing more.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            val density = resources.displayMetrics.density
            // Round UP so the labels never sit a fraction under the
            // phone buttons; the menu background fills exactly this
            // safe area, so no blank band appears below the labels.
            safeBottomDp = kotlin.math.ceil(bars.bottom / density).toInt()
            applySafeBottom()
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
        // Predictive back (Android 13+): route the phone back button to the
        // page so it closes open sheets/popups one by one instead of
        // leaving the app with a page still open.
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                OnBackInvokedCallback { handleBackPress() }
            )
        }
        openAdhkarIfRequested(intent)
        openNotificationsIfRequested(intent)
        web.loadUrl("file:///android_asset/index.html")
        // Re-arm the stored schedule immediately on open, before the page
        // even loads, so the alarms exist even if the app is closed again
        // seconds later. The page then refreshes the list as usual.
        AdminNotifications.schedulePeriodic(this)
        AdminNotifications.checkAsync(this)
        AdhanUpdate.checkAsync(this)
        try {
            val stored = getSharedPreferences("adhan", Context.MODE_PRIVATE)
                .getString("list", null)
            if (stored != null) Scheduler.scheduleAll(this, stored)
        } catch (e: Exception) { }
        // One combined permission request. Separate back-to-back requests
        // (and jumping to exact-alarm settings) cancelled each other, so
        // location never activated.
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.ACCESS_FINE_LOCATION)
            wanted.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (wanted.isNotEmpty()) {
            // Battery guidance waits until this combined notification +
            // location request has finished (see onRequestPermissionsResult).
            requestPermissions(wanted.toTypedArray(), REQ_STARTUP)
        } else if (hasLocationPermission()) {
            // Permissions already settled on an earlier opening: the page
            // auto-detects the city on load; don't jump to exact-alarm
            // settings in the middle of it, and show the battery guidance
            // (only if not already unrestricted) once the page is up.
            deferExactAlarm()
            queueBatteryGuidance(1600)
        } else {
            pendingExactAlarm = true
            queueBatteryGuidance(1600)
            if (!batteryGuidancePending) releaseExactAlarm()
        }
    }

    /** Push the stored bottom inset into the page as --safe-bottom.
     *  No-op until the page has finished loading (the value is kept in
     *  safeBottomDp and applied from onPageFinished), so the injection
     *  can no longer be lost to an early insets callback. */
    private fun applySafeBottom() {
        if (!pageFinished || !::web.isInitialized) return
        web.evaluateJavascript(
            "document.documentElement.style.setProperty('--safe-bottom','" +
                safeBottomDp + "px')", null)
    }

    private fun deferExactAlarm() {
        pendingExactAlarm = true
        handler.postDelayed({ releaseExactAlarm() }, 25000)
    }

    private fun releaseExactAlarm() {
        // Never jump to exact-alarm settings over the battery guidance
        // while the user is still reading it.
        if (batteryGuidancePending) return
        if (!pendingExactAlarm) return
        pendingExactAlarm = false
        maybeExactAlarmSettings()
    }

    private fun isBatteryUnrestricted(): Boolean {
        return try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) { false }
    }

    /** HONOR/Huawei-style battery managers kill closed apps and can stop
     *  the adhan even though setAlarmClock fired. After the notification
     *  and location permissions have settled, show the elegant in-app
     *  guidance explaining unrestricted battery use — once only on first open after install,
     *  and never at all when the exemption is already granted. */
    private fun queueBatteryGuidance(delayMs: Long) {
        if (batteryGuidanceQueued) return
        // Shown once only, on first open after install.
        val prefs = getSharedPreferences("muezzin", Context.MODE_PRIVATE)
        if (prefs.getBoolean("battery_guidance_shown_once", false)) return
        if (isBatteryUnrestricted()) {
            prefs.edit().putBoolean("battery_guidance_shown_once", true).apply()
            return
        }
        batteryGuidanceQueued = true
        batteryGuidancePending = true
        batteryGuidanceAttempts = 0
        handler.postDelayed({ tryShowBatteryGuidance() }, delayMs)
    }

    private fun tryShowBatteryGuidance() {
        if (!batteryGuidancePending) return
        if (isBatteryUnrestricted()) { finishBatteryGuidance(); return }
        batteryGuidanceAttempts++
        web.evaluateJavascript(
            "window.showBatteryGuidance?window.showBatteryGuidance():false"
        ) { value ->
            if (value != null && value.contains("queued")) {
                // Queued behind the location notice in the page: it
                // will show itself once that notice is dismissed.
                // Stay pending (exact-alarm settings keep waiting)
                // and do not mark it shown yet.
            } else if (value != null && value.contains("true")) {
                getSharedPreferences("muezzin", Context.MODE_PRIVATE).edit()
                    .putBoolean("battery_guidance_shown_once", true).apply()
                // Guidance is on screen; it stays pending until the user
                // taps «موافق». It is an alert only — no settings button,
                // because opening settings from here triggered the exit
                // confirmation instead on the user's phone.
            } else if (batteryGuidanceAttempts < 12) {
                // Page not ready yet; keep trying briefly.
                handler.postDelayed({ tryShowBatteryGuidance() }, 700)
            } else {
                // Never block the rest of startup forever.
                finishBatteryGuidance()
            }
        }
    }


    private fun finishBatteryGuidance() {
        batteryGuidancePending = false
        releaseExactAlarm()
    }

    override fun onResume() {
        super.onResume()
        // Navigation mode / bars may have changed while away: refresh
        // the insets so the bottom menu re-seats above the buttons.
        if (::root.isInitialized) ViewCompat.requestApplyInsets(root)
        applySafeBottom()
        // The exemption was granted while away (the user followed the
        // alert into their phone's battery settings): close the
        // guidance instead of showing it again.
        if (batteryGuidancePending && isBatteryUnrestricted()) {
            handler.postDelayed({
                if (::web.isInitialized) {
                    web.evaluateJavascript(
                        "window.hideBatteryGuidance&&window.hideBatteryGuidance()",
                        null)
                }
                finishBatteryGuidance()
            }, 400)
        }
    }

    private fun maybeExactAlarmSettings() {
        // No once-ever gate: if the permission is ever lost (update,
        // reinstall, system change) ask again instead of silently leaving
        // reminders inexact forever. The adhan itself no longer needs it.
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) { }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_STARTUP) {
            // Notification + location permissions have now settled:
            // the battery guidance comes next.
            queueBatteryGuidance(1200)
            if (hasLocationPermission()) {
                // City changes by itself the moment permission is granted:
                // tell the page, which auto-locates unless a city was
                // picked manually. Exact-alarm settings wait until the
                // location finishes (or the page says to skip).
                deferExactAlarm()
                web.evaluateJavascript(
                    "window.onLocationPermissionGranted?window.onLocationPermissionGranted():'skip'"
                ) { value ->
                    if (value == null || value.contains("skip")) releaseExactAlarm()
                }
            } else {
                pendingExactAlarm = true
                if (!batteryGuidancePending) releaseExactAlarm()
            }
        }
        if (requestCode == REQ_LOCATION && pendingLocation) {
            pendingLocation = false
            if (hasLocationPermission()) locate()
            else locationError("لم يُسمح للتطبيق باستخدام الموقع. اسمح له من إعدادات الهاتف، أو اختر مدينتك من القائمة.")
        }
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun startLocation() {
        if (!hasLocationPermission()) {
            pendingLocation = true
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ), REQ_LOCATION
            )
            return
        }
        locate()
    }

    private fun locate() {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { try { lm.isProviderEnabled(it) } catch (e: Exception) { false } }
        if (providers.isEmpty()) {
            locationError("خدمة الموقع مغلقة في هاتفك. فعّلها من الإعدادات ثم حاول مرة أخرى، أو اختر مدينتك من القائمة.")
            return
        }
        // Fresh last-known fix is enough for prayer times.
        var best: Location? = null
        for (p in providers + LocationManager.PASSIVE_PROVIDER) {
            try {
                val l = lm.getLastKnownLocation(p) ?: continue
                if (best == null || l.time > best.time) best = l
            } catch (e: Exception) { }
        }
        if (best != null && System.currentTimeMillis() - best.time < 5 * 60 * 1000L) {
            locationOk(best)
            return
        }
        stopListening()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                stopListening()
                locationOk(location)
            }
            @Deprecated("deprecated")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
            override fun onProviderEnabled(provider: String) { }
            override fun onProviderDisabled(provider: String) { }
        }
        locationListener = listener
        var requested = false
        for (p in providers) {
            try {
                lm.requestLocationUpdates(p, 0L, 0f, listener, Looper.getMainLooper())
                requested = true
            } catch (e: Exception) { }
        }
        if (!requested) {
            if (best != null) locationOk(best)
            else locationError(null)
            return
        }
        // After 20s fall back to any last-known fix rather than failing.
        handler.postDelayed({
            if (locationListener === listener) {
                stopListening()
                if (best != null) locationOk(best) else locationError(null)
            }
        }, 20000)
    }

    private fun stopListening() {
        val listener = locationListener ?: return
        locationListener = null
        try {
            (getSystemService(Context.LOCATION_SERVICE) as LocationManager)
                .removeUpdates(listener)
        } catch (e: Exception) { }
    }

    private fun locationOk(location: Location) {
        // Reverse-geocode so the screen names the actual city, not the
        // previously selected one. Runs off the UI thread; on any failure
        // the page falls back to the nearest city in its own list.
        Thread {
            var city = ""
            var country = ""
            try {
                @Suppress("DEPRECATION")
                val addresses = Geocoder(this, Locale("ar"))
                    .getFromLocation(location.latitude, location.longitude, 1)
                val a = addresses?.firstOrNull()
                if (a != null) {
                    city = a.locality ?: a.subAdminArea ?: a.adminArea ?: ""
                    country = a.countryName ?: ""
                }
            } catch (e: Exception) { }
            runOnUiThread {
                web.evaluateJavascript(
                    "window.onNativeLocation&&window.onNativeLocation(" +
                        location.latitude + "," + location.longitude + "," +
                        JSONObject.quote(city) + "," + JSONObject.quote(country) + ")",
                    null
                )
                releaseExactAlarm()
            }
        }.start()
    }

    private fun locationError(message: String?) {
        val msg = message ?: "تأكد من تفعيل خدمة الموقع في هاتفك والسماح للتطبيق باستخدامها، أو اختر مدينتك من القائمة."
        web.evaluateJavascript(
            "window.onNativeLocationError&&window.onNativeLocationError(" +
                JSONObject.quote(msg) + ")", null
        )
        releaseExactAlarm()
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBackPress()
    }

    /** Back closes the topmost open page (popup, then settings) one at a
     *  time; only with nothing open does it leave the app. */
    private fun handleBackPress() {
        if (!::web.isInitialized) { finish(); return }
        web.evaluateJavascript(
            "window.handleBack?window.handleBack():false"
        ) { value ->
            if (value == null || !value.contains("true")) finish()
        }
    }

    companion object {
        private const val REQ_STARTUP = 10
        private const val REQ_LOCATION = 11
    }
}

object Scheduler {
    fun scheduleAll(context: Context, json: String) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = context.getSharedPreferences("adhan", Context.MODE_PRIVATE)

        // Cancel every alarm armed by the previous schedule first, so a
        // changed city/time never leaves a stale alarm behind and the new
        // list below is the only one that can fire.
        try {
            val old = JSONArray(prefs.getString("codes", "[]"))
            for (i in 0 until old.length()) {
                val entry = old.getJSONObject(i)
                val cls = when {
                    entry.optBoolean("a") -> AdhkarReceiver::class.java
                    entry.optBoolean("r") -> ReminderReceiver::class.java
                    else -> AdhanReceiver::class.java
                }
                val oldPi = PendingIntent.getBroadcast(
                    context, entry.getInt("c"), Intent(context, cls),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (oldPi != null) { am.cancel(oldPi); oldPi.cancel() }
            }
        } catch (e: Exception) { }

        val codes = JSONArray()
        val arr = JSONArray(json)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val t = o.getLong("t")
            val name = o.optString("name", "الصلاة")
            if (t <= System.currentTimeMillis()) continue
            val isReminder = o.optString("type") == "reminder"
            val isAdhkar = o.optString("type") == "adhkar"
            val intent = Intent(
                context,
                when {
                    isAdhkar -> AdhkarReceiver::class.java
                    isReminder -> ReminderReceiver::class.java
                    else -> AdhanReceiver::class.java
                }
            ).putExtra("name", name).putExtra("mins", o.optInt("mins", 0))
                .putExtra("kind", o.optString("kind", "morning"))
            val code = when {
                isAdhkar -> ((t / 1000) xor 0x20000000L).toInt()
                isReminder -> ((t / 1000) xor 0x40000000L).toInt()
                else -> (t / 1000).toInt()
            }
            val pi = PendingIntent.getBroadcast(
                context, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            codes.put(JSONObject().put("c", code).put("r", isReminder).put("a", isAdhkar))
            if (isReminder || isAdhkar) {
                try {
                    if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                    } else {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                    }
                } catch (e: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                }
            } else {
                // The adhan is a real alarm clock: setAlarmClock() needs no
                // exact-alarm permission, is never deferred by Doze or app
                // standby, and its firing exempts the foreground service
                // from background-start restrictions — so it sounds at its
                // time even with the app fully closed, as in the first
                // versions. (The old exact-alarm path silently fell back to
                // a deferred inexact alarm whenever the exact-alarm
                // permission was not granted, and then the adhan only
                // sounded once the app was opened.)
                val showPi = PendingIntent.getActivity(
                    context, 96, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                try {
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(t, showPi), pi)
                } catch (e: Exception) {
                    try {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                    } catch (e2: Exception) {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
                    }
                }
            }
        }
        prefs.edit().putString("codes", codes.toString()).apply()
    }
}
