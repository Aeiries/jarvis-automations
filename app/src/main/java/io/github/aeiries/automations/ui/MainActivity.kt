package io.github.aeiries.automations.ui

import android.Manifest
import android.app.AlarmManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.engine.ActionExecutor
import io.github.aeiries.automations.engine.AlarmScheduler
import io.github.aeiries.automations.engine.AutomationService
import io.github.aeiries.automations.engine.UpdateChecker
import io.github.aeiries.automations.model.Macro

class MainActivity : AppCompatActivity() {

    private lateinit var store: MacroStore
    private lateinit var macroList: LinearLayout

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshSetupCard()
        }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshSetupCard()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Android 15 draws edge-to-edge: keep content clear of the status
        // and navigation bars (otherwise the Add button hides under them).
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootScroll)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        store = MacroStore(this)
        macroList = findViewById(R.id.macroList)

        findViewById<Button>(R.id.btnAdd).setOnClickListener {
            startActivity(Intent(this, EditMacroActivity::class.java))
        }
        findViewById<Button>(R.id.btnNotifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { openBatteryExemption() }
        findViewById<Button>(R.id.btnExactAlarm).setOnClickListener { openExactAlarmSettings() }
        findViewById<Button>(R.id.btnDnd).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "Open Settings → Notifications → Do Not Disturb → App access to allow this app.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        findViewById<Button>(R.id.btnBluetooth).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31) {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }

        findViewById<TextView>(R.id.updateStatus).text =
            "Version ${currentVersionName()} — updates are also checked automatically every day."
        findViewById<Button>(R.id.btnUpdate).setOnClickListener {
            val status = findViewById<TextView>(R.id.updateStatus)
            val button = findViewById<Button>(R.id.btnUpdate)
            button.isEnabled = false
            status.text = "Checking for updates…"
            UpdateChecker.checkNow(this) { outcome, apkUrl ->
                button.isEnabled = true
                status.text = when (outcome) {
                    UpdateChecker.Outcome.UP_TO_DATE ->
                        "You're on the latest version (${currentVersionName()})."
                    UpdateChecker.Outcome.UPDATE_READY -> {
                        if (apkUrl != null) UpdateChecker.openDownload(this, apkUrl)
                        "Update available — opening the download in your browser…"
                    }
                    UpdateChecker.Outcome.FAILED ->
                        "Couldn't check just now. Try again when you have a connection."
                }
            }
        }

        // Start the engine (also re-arms time alarms).
        AutomationService.start(this)
    }

    private fun currentVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    override fun onResume() {
        super.onResume()
        refreshSetupCard()
        renderMacros()
    }

    // ---- setup card -----------------------------------------------------

    private fun refreshSetupCard() {
        val notificationsOk = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val power = getSystemService(POWER_SERVICE) as PowerManager
        val batteryOk = power.isIgnoringBatteryOptimizations(packageName)
        val notificationManager =
            getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        val dndOk = notificationManager.isNotificationPolicyAccessGranted
        val bluetoothOk = Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        val exactOk = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()

        findViewById<Button>(R.id.btnNotifications).apply {
            isEnabled = !notificationsOk
            text = if (notificationsOk) "Notifications allowed ✓" else "Allow notifications"
        }
        findViewById<Button>(R.id.btnBattery).apply {
            isEnabled = !batteryOk
            text = if (batteryOk) "Battery exemption granted ✓"
            else "Exempt from battery optimization"
        }
        findViewById<Button>(R.id.btnExactAlarm).apply {
            isEnabled = !exactOk
            text = if (exactOk) "Exact alarms allowed ✓" else "Allow exact alarms"
        }
        findViewById<Button>(R.id.btnDnd).apply {
            isEnabled = !dndOk
            text = if (dndOk) "Do Not Disturb control allowed ✓"
            else "Allow Do Not Disturb control"
        }
        findViewById<Button>(R.id.btnBluetooth).apply {
            isEnabled = !bluetoothOk
            text = if (bluetoothOk) "Bluetooth allowed ✓" else "Allow Bluetooth"
        }
        findViewById<View>(R.id.setupCard).visibility =
            if (notificationsOk && batteryOk && dndOk && bluetoothOk && exactOk) View.GONE else View.VISIBLE
    }

    private fun openExactAlarmSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Open Settings → Apps → Special access → Alarms & reminders to allow this app.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openBatteryExemption() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (e: Exception) {
            // Fall back to the general battery settings list.
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Open Settings → Battery to exempt this app.", Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- macro list -----------------------------------------------------

    private fun renderMacros() {
        macroList.removeAllViews()
        val macros = store.loadAll()
        if (macros.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No macros yet. Tap “+ Add macro” to create one."
                setPadding(0, 24, 0, 0)
            }
            macroList.addView(empty)
            return
        }
        macros.forEach { macro -> macroList.addView(macroRow(macro)) }
    }

    private fun macroRow(macro: Macro): View {
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

        val title = TextView(this).apply {
            text = macro.name
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val summary = TextView(this).apply {
            text = macro.summary()
            textSize = 14f
        }

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val toggle = SwitchCompat(this).apply {
            isChecked = macro.enabled
            text = "On"
            setOnCheckedChangeListener { _, isChecked ->
                store.setEnabled(macro.id, isChecked)
                AlarmScheduler.scheduleAll(this@MainActivity)
                AutomationService.start(this@MainActivity)
            }
        }
        val test = Button(this).apply {
            text = "Test"
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Running “${macro.name}” once…", Toast.LENGTH_SHORT).show()
                ActionExecutor(this@MainActivity).run(macro)
            }
        }
        controls.addView(toggle)
        controls.addView(test)

        row.addView(title)
        row.addView(summary)
        row.addView(controls)

        row.setOnClickListener {
            val intent = Intent(this, EditMacroActivity::class.java)
                .putExtra(EditMacroActivity.EXTRA_MACRO_ID, macro.id)
            startActivity(intent)
        }
        row.setOnLongClickListener {
            AlertDialog.Builder(this)
                .setTitle("Delete macro?")
                .setMessage("Delete “${macro.name}”? This can't be undone.")
                .setPositiveButton("Delete") { _, _ ->
                    store.delete(macro.id)
                    AlarmScheduler.scheduleAll(this)
                    renderMacros()
                }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
        return row
    }
}
