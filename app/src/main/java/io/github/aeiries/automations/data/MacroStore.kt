package io.github.aeiries.automations.data

import android.content.Context
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
import io.github.aeiries.automations.model.MacroAction
import io.github.aeiries.automations.model.TriggerType
import org.json.JSONArray
import java.io.File
import java.util.UUID

/**
 * Persists macros as a JSON array in app-private internal storage
 * (filesDir/macros.json). Survives reboots and app updates; removed only if
 * the app is uninstalled or its data is cleared. Every read goes to disk, so
 * the UI, the foreground service and the receivers always see the same state.
 */
class MacroStore(context: Context) {

    private val file: File = File(context.applicationContext.filesDir, "macros.json")

    @Synchronized
    fun loadAll(): MutableList<Macro> {
        if (!file.exists()) {
            val seeded = seedMacros() + seedMacrosV2()
            saveAll(seeded)
            return seeded.toMutableList()
        }
        val loaded = try {
            val array = JSONArray(file.readText())
            val result = mutableListOf<Macro>()
            for (i in 0 until array.length()) {
                result.add(Macro.fromJson(array.getJSONObject(i)))
            }
            result
        } catch (e: Exception) {
            // Corrupt file: start clean rather than crash the engine.
            mutableListOf()
        }
        // v2 upgrade: append the new seed macros once (fixed ids make this
        // idempotent — if Dusty deletes one, it stays deleted).
        val existingIds = loaded.map { it.id }.toSet()
        val additions = seedMacrosV2().filter { it.id !in existingIds }
        if (additions.isNotEmpty()) {
            loaded.addAll(additions)
            saveAll(loaded)
        }
        return loaded
    }

    @Synchronized
    fun saveAll(macros: List<Macro>) {
        val array = JSONArray()
        macros.forEach { array.put(it.toJson()) }
        file.writeText(array.toString())
    }

    fun get(id: String): Macro? = loadAll().firstOrNull { it.id == id }

    @Synchronized
    fun upsert(macro: Macro) {
        val all = loadAll()
        val index = all.indexOfFirst { it.id == macro.id }
        if (index >= 0) all[index] = macro else all.add(macro)
        saveAll(all)
    }

    @Synchronized
    fun delete(id: String) {
        saveAll(loadAll().filterNot { it.id == id })
    }

    @Synchronized
    fun setEnabled(id: String, enabled: Boolean) {
        val all = loadAll()
        val index = all.indexOfFirst { it.id == id }
        if (index >= 0) {
            all[index] = all[index].copy(enabled = enabled)
            saveAll(all)
        }
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()

        /** Dusty's current MacroDroid set, created on first run only. */
        fun seedMacros(): List<Macro> {
            fun soundMacro(name: String, trigger: TriggerType, params: Map<String, String> = emptyMap()) =
                Macro(
                    id = newId(),
                    name = name,
                    enabled = true,
                    triggerType = trigger,
                    triggerParams = params,
                    actionType = ActionType.PLAY_SOUND,
                    // No file chosen yet: firing is a silent no-op until he picks a clip.
                    actionParams = mapOf("uri" to "", "label" to "")
                )
            return listOf(
                soundMacro("Charging", TriggerType.CHARGER_PLUGGED),
                soundMacro("Battery full", TriggerType.BATTERY_FULL),
                soundMacro("Low battery", TriggerType.BATTERY_LOW),
                soundMacro("Morning wake-up", TriggerType.TIME_OF_DAY, mapOf("time" to "07:00")),
                soundMacro("Boot", TriggerType.BOOT),
                soundMacro("Welcome home", TriggerType.WIFI_HOME, mapOf("ssid" to ""))
            )
        }

        /**
         * The v2 additions. Fixed ids, so they are added exactly once to an
         * existing install. Macros that need a permission or a choice from
         * Dusty before they can do anything sensible start disabled.
         */
        fun seedMacrosV2(): List<Macro> = listOf(
            Macro(
                id = "seed-v2-bedtime",
                name = "Bedtime",
                enabled = false,
                triggerType = TriggerType.CHARGER_PLUGGED,
                triggerParams = mapOf("windowStart" to "22:00", "windowEnd" to "05:00"),
                actions = listOf(
                    MacroAction(ActionType.PLAY_SOUND, mapOf("uri" to "", "label" to "")),
                    MacroAction(ActionType.SET_VOLUME, mapOf("percent" to "20", "stream" to "media")),
                    MacroAction(ActionType.SET_DND, mapOf("mode" to "on"))
                )
            ),
            Macro(
                id = "seed-v2-meds",
                name = "Medicine reminder",
                enabled = true,
                triggerType = TriggerType.TIME_OF_DAY,
                triggerParams = mapOf("time" to "10:00"),
                actions = listOf(
                    MacroAction(ActionType.SPEAK_TEXT, mapOf("text" to "Time for your medicines."))
                )
            ),
            Macro(
                id = "seed-v2-morning-brief",
                name = "Morning briefing",
                enabled = false,
                triggerType = TriggerType.TIME_OF_DAY,
                triggerParams = mapOf("time" to "07:00"),
                actions = listOf(
                    MacroAction(
                        ActionType.SPEAK_TEXT,
                        mapOf("text" to "Good morning. It's {time}. Your battery is at {battery} percent.")
                    )
                )
            ),
            Macro(
                id = "seed-v2-battery-20",
                name = "Battery 20%",
                enabled = true,
                triggerType = TriggerType.BATTERY_LEVEL,
                triggerParams = mapOf("percent" to "20", "direction" to "below"),
                actions = listOf(
                    MacroAction(
                        ActionType.SPEAK_TEXT,
                        mapOf("text" to "Battery is down to {battery} percent.")
                    )
                )
            ),
            Macro(
                id = "seed-v2-leaving-home",
                name = "Leaving home",
                enabled = true,
                triggerType = TriggerType.WIFI_LEFT,
                triggerParams = mapOf("ssid" to ""),
                actions = listOf(
                    MacroAction(ActionType.SET_VOLUME, mapOf("percent" to "80", "stream" to "media")),
                    MacroAction(ActionType.SHOW_NOTIFICATION, mapOf("text" to "Left Wi-Fi — out-and-about mode."))
                )
            ),
            Macro(
                id = "seed-v2-car",
                name = "Car mode",
                enabled = false,
                triggerType = TriggerType.BLUETOOTH_CONNECTED,
                triggerParams = mapOf("device" to ""),
                actions = listOf(
                    MacroAction(ActionType.SET_VOLUME, mapOf("percent" to "100", "stream" to "media")),
                    MacroAction(ActionType.OPEN_APP, mapOf("package" to "", "label" to ""))
                )
            ),
            Macro(
                id = "seed-v2-headphones",
                name = "Headphones in",
                enabled = true,
                triggerType = TriggerType.HEADSET_PLUGGED,
                triggerParams = emptyMap(),
                actions = listOf(
                    MacroAction(ActionType.SET_VOLUME, mapOf("percent" to "50", "stream" to "media"))
                )
            )
        )
    }
}
