package io.github.aeiries.automations.model

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime

enum class TriggerType(val key: String, val label: String) {
    CHARGER_PLUGGED("charger_plugged", "Charger plugged in"),
    CHARGER_UNPLUGGED("charger_unplugged", "Charger unplugged"),
    BATTERY_FULL("battery_full", "Battery full (100%)"),
    BATTERY_LOW("battery_low", "Battery low"),
    BATTERY_LEVEL("battery_level", "Battery reaches a level"),
    BOOT("boot", "Phone finished booting"),
    TIME_OF_DAY("time_of_day", "Time of day"),
    WIFI_HOME("wifi_home", "Connected to home Wi-Fi"),
    WIFI_LEFT("wifi_left", "Leave a Wi-Fi network"),
    BLUETOOTH_CONNECTED("bluetooth_connected", "Bluetooth device connects"),
    HEADSET_PLUGGED("headset_plugged", "Headphones plugged in");

    companion object {
        fun fromKey(key: String): TriggerType =
            entries.firstOrNull { it.key == key } ?: CHARGER_PLUGGED
    }
}

enum class ActionType(val key: String, val label: String) {
    PLAY_SOUND("play_sound", "Play a sound"),
    SPEAK_TEXT("speak_text", "Speak text"),
    SHOW_NOTIFICATION("show_notification", "Show a notification"),
    SET_VOLUME("set_volume", "Set volume"),
    SET_DND("set_dnd", "Do Not Disturb"),
    OPEN_APP("open_app", "Open an app");

    companion object {
        fun fromKey(key: String): ActionType =
            entries.firstOrNull { it.key == key } ?: PLAY_SOUND
    }
}

/** One step of a macro. A macro runs its actions in order. */
data class MacroAction(
    val type: ActionType,
    val params: Map<String, String>
) {
    fun summary(): String = when (type) {
        ActionType.PLAY_SOUND -> {
            val label = params["label"].orEmpty()
            val uri = params["uri"].orEmpty()
            when {
                uri.isBlank() -> "Choose a sound"
                label.isNotBlank() -> "Play \"$label\""
                else -> "Play a sound"
            }
        }
        ActionType.SPEAK_TEXT -> {
            val text = params["text"].orEmpty()
            if (text.isBlank()) "Speak (no text set)" else "Speak \"$text\""
        }
        ActionType.SHOW_NOTIFICATION -> {
            val text = params["text"].orEmpty()
            if (text.isBlank()) "Notify (no text set)" else "Notify \"$text\""
        }
        ActionType.SET_VOLUME -> {
            val stream = if (params["stream"] == "ring") "Ring" else "Media"
            "$stream volume to ${params["percent"] ?: "50"}%"
        }
        ActionType.SET_DND ->
            if (params["mode"] == "off") "Do Not Disturb off" else "Do Not Disturb on"
        ActionType.OPEN_APP -> {
            val label = params["label"].orEmpty()
            if (label.isBlank()) "Open an app (not chosen)" else "Open $label"
        }
    }

    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("type", type.key)
        obj.put("params", JSONObject(params))
        return obj
    }

    companion object {
        fun fromJson(obj: JSONObject): MacroAction {
            val json = obj.optJSONObject("params") ?: JSONObject()
            val map = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = json.optString(k, "")
            }
            return MacroAction(ActionType.fromKey(obj.optString("type")), map)
        }
    }
}

/**
 * One automation rule: one trigger, one or more actions. Params are flat
 * string maps so the JSON format stays trivial and forward-compatible:
 *  - time_of_day:        "time" -> "07:00"
 *  - wifi_home/wifi_left:"ssid" -> network name ("" = any / not configured)
 *  - battery_level:      "percent" -> "20", "direction" -> "below" | "above"
 *  - bluetooth_connected:"device" -> device name ("" = any device)
 *  - any trigger:        "windowStart"/"windowEnd" -> "22:00" (optional
 *                        active-hours window; both blank = always active)
 *  - play_sound:         "uri", "label"
 *  - speak_text:         "text" (may contain {time}, {battery}, {date})
 *  - show_notification:  "text"
 *  - set_volume:         "percent", "stream" -> "media" | "ring"
 *  - set_dnd:            "mode" -> "on" | "off"
 *  - open_app:           "package", "label"
 */
data class Macro(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val triggerType: TriggerType,
    val triggerParams: Map<String, String>,
    val actions: List<MacroAction>
) {
    /** Convenience for the common single-action case. */
    constructor(
        id: String,
        name: String,
        enabled: Boolean,
        triggerType: TriggerType,
        triggerParams: Map<String, String>,
        actionType: ActionType,
        actionParams: Map<String, String>
    ) : this(id, name, enabled, triggerType, triggerParams, listOf(MacroAction(actionType, actionParams)))

    val actionType: ActionType get() = actions.firstOrNull()?.type ?: ActionType.PLAY_SOUND
    val actionParams: Map<String, String> get() = actions.firstOrNull()?.params ?: emptyMap()

    fun triggerSummary(): String = when (triggerType) {
        TriggerType.TIME_OF_DAY ->
            "At ${triggerParams["time"] ?: "07:00"}"
        TriggerType.WIFI_HOME -> {
            val ssid = triggerParams["ssid"].orEmpty()
            if (ssid.isBlank()) "On home Wi-Fi (not set up yet)" else "On Wi-Fi \"$ssid\""
        }
        TriggerType.WIFI_LEFT -> {
            val ssid = triggerParams["ssid"].orEmpty()
            if (ssid.isBlank()) "On leaving any Wi-Fi" else "On leaving Wi-Fi \"$ssid\""
        }
        TriggerType.BATTERY_LEVEL -> {
            val percent = triggerParams["percent"] ?: "20"
            val direction = if (triggerParams["direction"] == "above") "rises to" else "falls to"
            "Battery $direction $percent%"
        }
        TriggerType.BLUETOOTH_CONNECTED -> {
            val device = triggerParams["device"].orEmpty()
            if (device.isBlank()) "When a Bluetooth device connects" else "When \"$device\" connects"
        }
        else -> triggerType.label
    }

    fun actionSummary(): String =
        if (actions.isEmpty()) "No actions" else actions.joinToString(", then ") { it.summary() }

    fun summary(): String {
        val base = "${triggerSummary()}  →  ${actionSummary()}"
        val start = triggerParams["windowStart"].orEmpty()
        val end = triggerParams["windowEnd"].orEmpty()
        return if (start.isNotBlank() && end.isNotBlank()) "$base  (only $start–$end)" else base
    }

    /** True when the macro's optional active-hours window includes [now]. */
    fun isInWindow(now: LocalTime = LocalTime.now()): Boolean {
        val start = parseTime(triggerParams["windowStart"]) ?: return true
        val end = parseTime(triggerParams["windowEnd"]) ?: return true
        return if (start <= end) {
            now >= start && now < end
        } else {
            // Window wraps midnight, e.g. 22:00–05:00.
            now >= start || now < end
        }
    }

    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("name", name)
        obj.put("enabled", enabled)
        obj.put("triggerType", triggerType.key)
        obj.put("triggerParams", JSONObject(triggerParams))
        val array = JSONArray()
        actions.forEach { array.put(it.toJson()) }
        obj.put("actions", array)
        return obj
    }

    companion object {
        private fun parseTime(value: String?): LocalTime? {
            if (value.isNullOrBlank()) return null
            val parts = value.split(":")
            val hour = parts.getOrNull(0)?.toIntOrNull() ?: return null
            val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
            return try {
                LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
            } catch (e: Exception) {
                null
            }
        }

        fun fromJson(obj: JSONObject): Macro {
            fun params(name: String): Map<String, String> {
                val json = obj.optJSONObject(name) ?: return emptyMap()
                val map = mutableMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = json.optString(k, "")
                }
                return map
            }
            val actions = mutableListOf<MacroAction>()
            val array = obj.optJSONArray("actions")
            if (array != null) {
                for (i in 0 until array.length()) {
                    actions.add(MacroAction.fromJson(array.getJSONObject(i)))
                }
            } else if (obj.has("actionType")) {
                // v1 format: a single action stored flat on the macro.
                actions.add(
                    MacroAction(
                        ActionType.fromKey(obj.optString("actionType")),
                        params("actionParams")
                    )
                )
            }
            return Macro(
                id = obj.optString("id"),
                name = obj.optString("name"),
                enabled = obj.optBoolean("enabled", true),
                triggerType = TriggerType.fromKey(obj.optString("triggerType")),
                triggerParams = params("triggerParams"),
                actions = actions
            )
        }
    }
}
