package io.github.aeiries.automations.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.model.TriggerType

/** Fires a time_of_day macro, then re-arms it for tomorrow. */
class TimeAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val macroId = intent.getStringExtra(EXTRA_MACRO_ID) ?: return
        val macro = MacroStore(context).get(macroId) ?: return
        if (macro.enabled && macro.triggerType == TriggerType.TIME_OF_DAY && macro.isInWindow()) {
            // goAsync keeps the process alive briefly: playing a sound or
            // starting TTS is asynchronous, and a plain onReceive return
            // would let Android kill the process before anything is heard.
            val pending = goAsync()
            ActionExecutor(context).run(macro)
            Handler(Looper.getMainLooper()).postDelayed({ pending.finish() }, 10_000)
        }
        // Daily recurrence: schedule the next occurrence regardless, so a
        // macro that was temporarily disabled doesn't lose its alarm chain.
        AlarmScheduler.scheduleAll(context)
    }

    companion object {
        const val ACTION_FIRE = "io.github.aeiries.automations.FIRE_TIME_MACRO"
        const val EXTRA_MACRO_ID = "macro_id"
    }
}
