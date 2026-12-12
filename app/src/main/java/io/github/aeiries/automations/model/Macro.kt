package io.github.aeiries.automations.model

import org.json.JSONObject

enum class TriggerType(val key: String, val label: String) {
    CHARGER_PLUGGED("charger_plugged", "Charger plugged in"),
    CHARGER_UNPLUGGED("charger_unplugged", "Charger unplugged"),
    BATTERY_FULL("battery_full", "Battery full (100%)"),
    BATTERY_LOW("battery_low", "Battery low"),
    BOOT("boot", "Phone finished booting"),
    TIME_OF_DAY("time_of_day", "Time of day"),
    WIFI_HOME("wifi_home", "Connected to home Wi-Fi");

    companion object {
        fun fromKey(key: String): TriggerType =
            entries.firstOrNull { it.key == key } ?: CHARGER_PLUGGED
    }
}

enum class ActionType(val key: String, val label: String) {
    PLAY_SOUND("play_sound", "Play a sound"),
    SPEAK_TEXT("speak_text", "Speak text"),
    SHOW_NOTIFICATION("show_notification", "Show a notification"),
    SET_VOLUME("set_volume", "Set media volume");

    companion object {
        fun fromKey(key: String): ActionType =
            entries.firstOrNull { it.key == key } ?: PLAY_SOUND
    }
}

/**
 * One automation rule. Params are flat string maps so the JSON format stays
 * trivial and forward-compatible:
 *  - time_of_day:      "time" -> "07:00"
 *  - wifi_home:        "ssid" -> network name ("" = not configured yet)
 *  - play_sound:       "uri" -> content URI ("" = no file chosen), "label" -> display name
 *  - speak_text:       "text" -> text to speak
 *  - show_notification:"text" -> notification body
 *  - set_volume:       "percent" -> "0".."100"
 */
data class Macro(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val triggerType: TriggerType,
    val triggerParams: Map<String, String>,
    val actionType: ActionType,
    val actionParams: Map<String, String>
) {
    fun triggerSummary(): String = when (triggerType) {
        TriggerType.TIME_OF_DAY ->
            "At ${triggerParams["time"] ?: "07:00"}"
        TriggerType.WIFI_HOME -> {
            val ssid = triggerParams["ssid"].orEmpty()
            if (ssid.isBlank()) "On home Wi-Fi (not set up yet)" else "On Wi-Fi \"$ssid\""
        }
        else -> triggerType.label
    }

    fun actionSummary(): String = when (actionType) {
        ActionType.PLAY_SOUND -> {
            val label = actionParams["label"].orEmpty()
            val uri = actionParams["uri"].orEmpty()
            when {
                uri.isBlank() -> "Choose a sound"
                label.isNotBlank() -> "Play \"$label\""
                else -> "Play a sound"
            }
        }
        ActionType.SPEAK_TEXT -> {
            val text = actionParams["text"].orEmpty()
            if (text.isBlank()) "Speak (no text set)" else "Speak \"$text\""
        }
        ActionType.SHOW_NOTIFICATION -> {
            val text = actionParams["text"].orEmpty()
            if (text.isBlank()) "Notify (no text set)" else "Notify \"$text\""
        }
        ActionType.SET_VOLUME -> "Set volume to ${actionParams["percent"] ?: "50"}%"
    }

    fun summary(): String = "${triggerSummary()}  →  ${actionSummary()}"

    fun toJson(): JSONObject {
        val obj = JSONObject()
        obj.put("id", id)
        obj.put("name", name)
        obj.put("enabled", enabled)
        obj.put("triggerType", triggerType.key)
        obj.put("triggerParams", JSONObject(triggerParams))
        obj.put("actionType", actionType.key)
        obj.put("actionParams", JSONObject(actionParams))
        return obj
    }

    companion object {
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
            return Macro(
                id = obj.optString("id"),
                name = obj.optString("name"),
                enabled = obj.optBoolean("enabled", true),
                triggerType = TriggerType.fromKey(obj.optString("triggerType")),
                triggerParams = params("triggerParams"),
                actionType = ActionType.fromKey(obj.optString("actionType")),
                actionParams = params("actionParams")
            )
        }
    }
}
