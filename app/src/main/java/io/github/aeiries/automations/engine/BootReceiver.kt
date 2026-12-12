package io.github.aeiries.automations.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * On boot: start the engine service (which fires any "boot" macros and
 * re-registers the runtime receivers) and re-arm the time-of-day alarms,
 * which AlarmManager does not persist across reboots.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val serviceIntent = Intent(context, AutomationService::class.java).apply {
            action = AutomationService.ACTION_BOOT
        }
        ContextCompat.startForegroundService(context, serviceIntent)
        AlarmScheduler.scheduleAll(context)
    }
}
