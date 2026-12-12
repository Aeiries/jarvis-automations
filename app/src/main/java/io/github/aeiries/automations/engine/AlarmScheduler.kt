package io.github.aeiries.automations.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.model.TriggerType
import java.util.Calendar

/**
 * Schedules one daily AlarmManager alarm per enabled time_of_day macro.
 * Uses an exact alarm when the user has granted that permission
 * (SCHEDULE_EXACT_ALARM), and falls back to setAndAllowWhileIdle otherwise —
 * the macro still fires, just possibly a few minutes late under Doze.
 */
object AlarmScheduler {

    fun scheduleAll(context: Context) {
        val store = MacroStore(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        store.loadAll()
            .filter { it.triggerType == TriggerType.TIME_OF_DAY }
            .forEach { macro ->
                val pending = pendingIntent(context, macro.id)
                if (!macro.enabled) {
                    alarmManager.cancel(pending)
                    return@forEach
                }
                val triggerAt = nextOccurrence(macro.triggerParams["time"] ?: "07:00")
                val canExact = Build.VERSION.SDK_INT < 31 || alarmManager.canScheduleExactAlarms()
                try {
                    if (canExact) {
                        alarmManager.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, triggerAt, pending
                        )
                    } else {
                        alarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, triggerAt, pending
                        )
                    }
                } catch (e: SecurityException) {
                    // Exact-alarm permission was revoked between check and set.
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                }
            }
    }

    fun nextOccurrence(time: String): Long {
        val parts = time.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 7
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun pendingIntent(context: Context, macroId: String): PendingIntent {
        val intent = Intent(context, TimeAlarmReceiver::class.java).apply {
            action = TimeAlarmReceiver.ACTION_FIRE
            putExtra(TimeAlarmReceiver.EXTRA_MACRO_ID, macroId)
        }
        return PendingIntent.getBroadcast(
            context,
            macroId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
