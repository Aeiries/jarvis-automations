package io.github.aeiries.automations.data

import android.content.Context
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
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
            val seeded = seedMacros()
            saveAll(seeded)
            return seeded.toMutableList()
        }
        return try {
            val array = JSONArray(file.readText())
            val result = mutableListOf<Macro>()
            for ( i in 0 until array.length()) {
                result.add(Macro.fromJson(array.getJSONObject(i)))
            }
            result
        } catch (e: Exception) {
            // Corrupt file: start clean rather than crash the engine.
            mutableListOf()
        }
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
    }
}
