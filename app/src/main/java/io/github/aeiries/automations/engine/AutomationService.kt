package io.github.aeiries.automations.engine

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.model.Macro
import io.github.aeiries.automations.model.TriggerType
import io.github.aeiries.automations.ui.MainActivity

/**
 * The engine. Runs in the foreground (with a quiet persistent notification,
 * the same approach MacroDroid uses) so Android doesn't kill it, and:
 *  - runtime-registers receivers for power connected/disconnected,
 *    battery low / battery-changed (100% edge and level crossings),
 *    Bluetooth connections and headphone plugs,
 *  - watches Wi-Fi connections with a NetworkCallback for home-Wi-Fi and
 *    leaving-Wi-Fi macros,
 *  - fires "boot" macros when started by the BootReceiver.
 * Time-of-day macros are handled separately by AlarmManager + TimeAlarmReceiver.
 */
class AutomationService : Service() {

    private lateinit var store: MacroStore
    private lateinit var executor: ActionExecutor

    private var powerReceiverRegistered = false

    /** True once battery_full has fired for the current charge session. */
    private var fullFiredThisCharge = false

    /** Last battery percent seen, for battery_level crossing detection. */
    private var lastPercent: Int? = null

    /** Last SSID seen, so Wi-Fi macros fire once per connection. */
    private var lastSsid: String? = null

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    fullFiredThisCharge = false
                    fireMacros(TriggerType.CHARGER_PLUGGED)
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    fullFiredThisCharge = false
                    fireMacros(TriggerType.CHARGER_UNPLUGGED)
                }
                Intent.ACTION_BATTERY_LOW -> fireMacros(TriggerType.BATTERY_LOW)
                Intent.ACTION_BATTERY_CHANGED -> handleBatteryChanged(intent)
                Intent.ACTION_HEADSET_PLUG -> {
                    if (intent.getIntExtra("state", 0) == 1) {
                        fireMacros(TriggerType.HEADSET_PLUGGED)
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val name = bluetoothDeviceName(intent)
                    fireMacros(TriggerType.BLUETOOTH_CONNECTED) { macro ->
                        val wanted = macro.triggerParams["device"].orEmpty()
                        wanted.isBlank() ||
                            (name != null && wanted.equals(name, ignoreCase = true))
                    }
                }
            }
        }
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return
            val ssid = currentSsid(caps) ?: return
            if (ssid == lastSsid) return
            val previous = lastSsid
            lastSsid = ssid
            if (previous != null) {
                // Moved from one network to another: that is also "leaving".
                fireWifiLeft(previous)
            }
            fireMacros(TriggerType.WIFI_HOME) { macro ->
                macro.triggerParams["ssid"].orEmpty().equals(ssid, ignoreCase = true)
            }
        }

        override fun onLost(network: Network) {
            val previous = lastSsid
            lastSsid = null
            if (previous != null) {
                fireWifiLeft(previous)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = MacroStore(this)
        executor = ActionExecutor(this)
        startForegroundWithNotification()
        registerPowerReceiver()
        registerWifiCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Alarms don't survive reboot or edits; (re)arming here covers both.
        AlarmScheduler.scheduleAll(this)
        // Daily self-update check (throttled inside UpdateChecker).
        UpdateChecker.maybeCheck(this)
        if (intent?.action == ACTION_BOOT) {
            fireMacros(TriggerType.BOOT)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // User swiped the app away from Recents: schedule a restart so the
        // engine comes back instead of staying dead until the next open/boot.
        try {
            val restartIntent = Intent(this, AutomationService::class.java)
            val pending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(
                    this, 1002, restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                PendingIntent.getService(
                    this, 1002, restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC,
                System.currentTimeMillis() + 2000,
                pending
            )
        } catch (e: Exception) {
            // Best effort only; START_STICKY and BootReceiver are other paths back.
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (powerReceiverRegistered) {
            try { unregisterReceiver(powerReceiver) } catch (_: Exception) {}
            powerReceiverRegistered = false
        }
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(wifiCallback)
        } catch (_: Exception) {}
        executor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- triggers -------------------------------------------------------

    private fun handleBatteryChanged(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (level < 0 || scale <= 0) return
        val percent = level * 100 / scale
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        if (percent >= 100 && charging) {
            if (!fullFiredThisCharge) {
                fullFiredThisCharge = true
                fireMacros(TriggerType.BATTERY_FULL)
            }
        } else if (percent < 100) {
            // Re-arm once it drops below full (e.g. unplugged at 100, used, replugged).
            fullFiredThisCharge = fullFiredThisCharge && charging
        }
        // Battery-level crossings (edge-detected against the previous reading).
        val previous = lastPercent
        lastPercent = percent
        if (previous != null && previous != percent) {
            fireMacros(TriggerType.BATTERY_LEVEL) { macro ->
                val target = macro.triggerParams["percent"]?.toIntOrNull() ?: -1
                if (target < 0) {
                    false
                } else if (macro.triggerParams["direction"] == "above") {
                    previous < target && percent >= target
                } else {
                    previous > target && percent <= target
                }
            }
        }
    }

    private fun fireWifiLeft(leftSsid: String) {
        fireMacros(TriggerType.WIFI_LEFT) { macro ->
            val wanted = macro.triggerParams["ssid"].orEmpty()
            wanted.isBlank() || wanted.equals(leftSsid, ignoreCase = true)
        }
    }

    private fun bluetoothDeviceName(intent: Intent): String? {
        val device: BluetoothDevice? =
            if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
        // Reading the name needs BLUETOOTH_CONNECT on Android 12+; without
        // it this throws/returns null and only "any device" macros fire.
        return try {
            device?.name?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: SecurityException) {
            null
        }
    }

    private fun currentSsid(caps: NetworkCapabilities): String? {
        // transportInfo only carries a real SSID when the app holds location
        // permission; otherwise Android hands back "<unknown ssid>", which we
        // treat as "can't tell" and simply don't fire.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val info = caps.transportInfo as? WifiInfo ?: return null
        val ssid = info.ssid?.trim('"')?.trim()
        return ssid?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" }
    }

    private fun fireMacros(type: TriggerType, extraMatch: (Macro) -> Boolean = { true }) {
        store.loadAll()
            .filter { it.enabled && it.triggerType == type && it.isInWindow() && extraMatch(it) }
            .forEach { executor.run(it) }
    }

    // ---- plumbing -------------------------------------------------------

    private fun registerPowerReceiver() {
        if (powerReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_LOW)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(powerReceiver, filter)
        }
        powerReceiverRegistered = true
    }

    private fun registerWifiCallback() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(request, wifiCallback)
        } catch (e: Exception) {
            // No Wi-Fi watching on this device; other triggers are unaffected.
        }
    }

    private fun startForegroundWithNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    SERVICE_CHANNEL_ID,
                    getString(R.string.service_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.service_notification_text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                SERVICE_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(SERVICE_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_BOOT = "io.github.aeiries.automations.BOOT"
        private const val SERVICE_CHANNEL_ID = "automation_service"
        private const val SERVICE_NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, AutomationService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
