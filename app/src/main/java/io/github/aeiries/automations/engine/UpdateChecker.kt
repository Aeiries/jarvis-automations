package io.github.aeiries.automations.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.aeiries.automations.R
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Update check against the public GitHub repo.
 *
 * Once a day (throttled in SharedPreferences) the app fetches version.json
 * from the repo. If it names a newer versionCode than the installed build,
 * a notification offers the update; tapping it opens the APK in the
 * browser, which downloads and installs it like any other download.
 *
 * The app deliberately does NOT download or install updates itself:
 * Play Protect blocks sideloaded apps that hold the install-packages
 * permission as potential "droppers", so the browser does the install.
 *
 * Every failure is a quiet no-op: offline, server down, bad JSON — the
 * automations must never be disturbed by the updater.
 */
object UpdateChecker {

    private const val VERSION_URL =
        "https://raw.githubusercontent.com/Aeiries/jarvis-automations/main/version.json"
    private const val PREFS = "updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val KEY_NOTIFIED_CODE = "notified_code"
    private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 2001

    enum class Outcome { UP_TO_DATE, UPDATE_READY, FAILED }

    fun maybeCheck(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST_CHECK, 0) < CHECK_INTERVAL_MS) return
        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()
        val appContext = context.applicationContext
        thread(name = "update-check") { check(appContext) }
    }

    /** Manual check from the app's "Check for updates" button. Ignores the
     *  daily throttle and always re-offers the notification, then reports
     *  the outcome (and the APK URL when an update is ready) on the main
     *  thread. */
    fun checkNow(context: Context, onResult: (Outcome, String?) -> Unit) {
        val appContext = context.applicationContext
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_NOTIFIED_CODE, -1).apply()
        thread(name = "update-check-now") {
            val (outcome, apkUrl) = check(appContext)
            Handler(Looper.getMainLooper()).post { onResult(outcome, apkUrl) }
        }
    }

    /** Opens the APK download in the browser. */
    fun openDownload(context: Context, apkUrl: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            // No browser available; the notification tap uses the same path.
        }
    }

    private fun check(context: Context): Pair<Outcome, String?> {
        return try {
            val json = JSONObject(fetchText(VERSION_URL))
            val remoteCode = json.optInt("versionCode", -1)
            val remoteName = json.optString("versionName", "")
            val apkUrl = json.optString("apkUrl", "")
            if (remoteCode < 0 || apkUrl.isBlank()) return Outcome.FAILED to null
            if (remoteCode.toLong() <= installedVersionCode(context)) {
                return Outcome.UP_TO_DATE to null
            }
            notifyUpdate(context, apkUrl, remoteName, remoteCode)
            Outcome.UPDATE_READY to apkUrl
        } catch (e: Exception) {
            // Offline or a bad response: the daily check tries again tomorrow.
            Outcome.FAILED to null
        }
    }

    private fun installedVersionCode(context: Context): Long {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        return if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }

    private fun fetchText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.instanceFollowRedirects = true
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private fun notifyUpdate(context: Context, apkUrl: String, versionName: String, remoteCode: Int) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(KEY_NOTIFIED_CODE, -1) == remoteCode) return // Already told them.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val open = Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.update_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val label = context.getString(R.string.app_name)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle("$label update available")
            .setContentText(
                if (versionName.isNotBlank()) {
                    "Version $versionName is ready — tap to download it."
                } else {
                    "A new version is ready — tap to download it."
                }
            )
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        prefs.edit().putInt(KEY_NOTIFIED_CODE, remoteCode).apply()
    }
}
