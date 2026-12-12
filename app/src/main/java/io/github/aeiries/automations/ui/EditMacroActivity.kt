package io.github.aeiries.automations.ui

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.engine.AlarmScheduler
import io.github.aeiries.automations.engine.AutomationService
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
import io.github.aeiries.automations.model.TriggerType

class EditMacroActivity : AppCompatActivity() {

    private lateinit var store: MacroStore
    private var editing: Macro? = null

    private lateinit var nameInput: EditText
    private lateinit var triggerSpinner: Spinner
    private lateinit var actionSpinner: Spinner
    private lateinit var triggerConfig: LinearLayout
    private lateinit var actionConfig: LinearLayout

    // Working copies of config values (views are rebuilt when pickers change).
    private var timeValue: String = "07:00"
    private var ssidInput: EditText? = null
    private var soundUri: String = ""
    private var soundLabel: String = ""
    private var textInput: EditText? = null
    private var volumeSeek: SeekBar? = null
    private var volumeLabel: TextView? = null

    private val soundPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) { /* some providers don't grant persistable perms */ }
                soundUri = uri.toString()
                soundLabel = displayName(uri)
                rebuildActionConfig()
            }
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* saved either way */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        store = MacroStore(this)

        nameInput = findViewById(R.id.nameInput)
        triggerSpinner = findViewById(R.id.triggerSpinner)
        actionSpinner = findViewById(R.id.actionSpinner)
        triggerConfig = findViewById(R.id.triggerConfig)
        actionConfig = findViewById(R.id.actionConfig)

        val macroId = intent.getStringExtra(EXTRA_MACRO_ID)
        editing = macroId?.let { store.get(it) }
        editing?.let { macro ->
            nameInput.setText(macro.name)
            timeValue = macro.triggerParams["time"] ?: "07:00"
            soundUri = macro.actionParams["uri"].orEmpty()
            soundLabel = macro.actionParams["label"].orEmpty()
        }

        triggerSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            TriggerType.entries.map { it.label }
        )
        actionSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            ActionType.entries.map { it.label }
        )
        editing?.let {
            triggerSpinner.setSelection(TriggerType.entries.indexOf(it.triggerType))
            actionSpinner.setSelection(ActionType.entries.indexOf(it.actionType))
        }

        triggerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                rebuildTriggerConfig()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        actionSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                rebuildActionConfig()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        rebuildTriggerConfig()
        rebuildActionConfig()

        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
        val deleteButton = findViewById<Button>(R.id.btnDelete)
        if (editing != null) {
            deleteButton.visibility = View.VISIBLE
            deleteButton.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Delete macro?")
                    .setMessage("Delete “${editing?.name}”? This can't be undone.")
                    .setPositiveButton("Delete") { _, _ ->
                        editing?.let { store.delete(it.id) }
                        AlarmScheduler.scheduleAll(this)
                        finish()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    // ---- config builders --------------------------------------------------

    private fun selectedTrigger(): TriggerType = TriggerType.entries[triggerSpinner.selectedItemPosition]
    private fun selectedAction(): ActionType = ActionType.entries[actionSpinner.selectedItemPosition]

    private fun rebuildTriggerConfig() {
        triggerConfig.removeAllViews()
        ssidInput = null
        when (selectedTrigger()) {
            TriggerType.TIME_OF_DAY -> {
                val button = Button(this).apply {
                    text = "Time: $timeValue"
                    setOnClickListener {
                        val parts = timeValue.split(":")
                        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 7
                        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
                        TimePickerDialog(this@EditMacroActivity, { _, h, m ->
                            timeValue = String.format("%02d:%02d", h, m)
                            text = "Time: $timeValue"
                        }, hour, minute, true).show()
                    }
                }
                triggerConfig.addView(button)
                triggerConfig.addView(note("Fires once a day at this time. If Android asks, allow “exact alarms” for on-the-dot timing; otherwise it may drift a few minutes."))
            }
            TriggerType.WIFI_HOME -> {
                val input = EditText(this).apply {
                    hint = "Home Wi-Fi name (SSID)"
                    setText(editing?.triggerParams?.get("ssid").orEmpty())
                }
                ssidInput = input
                triggerConfig.addView(input)
                triggerConfig.addView(note("Android only reveals the Wi-Fi name to apps with location permission, so Jarvis Automations will ask for it when you save. Without it, this trigger simply won't fire — everything else still works."))
            }
            TriggerType.BATTERY_FULL ->
                triggerConfig.addView(note("Fires once when the battery reaches 100% while charging."))
            TriggerType.BOOT ->
                triggerConfig.addView(note("Fires shortly after the phone finishes starting up."))
            else -> { /* no configuration needed */ }
        }
    }

    private fun rebuildActionConfig() {
        actionConfig.removeAllViews()
        textInput = null
        volumeSeek = null
        volumeLabel = null
        when (selectedAction()) {
            ActionType.PLAY_SOUND -> {
                val status = TextView(this).apply {
                    text = when {
                        soundUri.isBlank() -> "No sound chosen yet — this macro stays silent until you pick one."
                        soundLabel.isNotBlank() -> "Sound: $soundLabel"
                        else -> "Sound chosen."
                    }
                }
                val button = Button(this).apply {
                    text = "Choose a sound…"
                    setOnClickListener { soundPicker.launch(arrayOf("audio/*")) }
                }
                actionConfig.addView(status)
                actionConfig.addView(button)
            }
            ActionType.SPEAK_TEXT -> {
                val input = EditText(this).apply {
                    hint = "Text to speak out loud"
                    setText(editing?.actionParams?.get("text").orEmpty())
                }
                textInput = input
                actionConfig.addView(input)
            }
            ActionType.SHOW_NOTIFICATION -> {
                val input = EditText(this).apply {
                    hint = "Notification text"
                    setText(editing?.actionParams?.get("text").orEmpty())
                }
                textInput = input
                actionConfig.addView(input)
            }
            ActionType.SET_VOLUME -> {
                val start = editing?.actionParams?.get("percent")?.toIntOrNull() ?: 50
                val label = TextView(this).apply { text = "Media volume: $start%" }
                val seek = SeekBar(this).apply {
                    max = 100
                    progress = start
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                            label.text = "Media volume: $value%"
                        }
                        override fun onStartTrackingTouch(bar: SeekBar?) {}
                        override fun onStopTrackingTouch(bar: SeekBar?) {}
                    })
                }
                volumeSeek = seek
                volumeLabel = label
                actionConfig.addView(label)
                actionConfig.addView(seek)
            }
        }
    }

    private fun note(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, 12, 0, 0)
    }

    // ---- save ---------------------------------------------------------------

    private fun save() {
        val trigger = selectedTrigger()
        val action = selectedAction()

        val triggerParams = when (trigger) {
            TriggerType.TIME_OF_DAY -> mapOf("time" to timeValue)
            TriggerType.WIFI_HOME -> mapOf("ssid" to (ssidInput?.text?.toString()?.trim() ?: ""))
            else -> editing?.takeIf { it.triggerType == trigger }?.triggerParams ?: emptyMap()
        }
        val actionParams = when (action) {
            ActionType.PLAY_SOUND -> mapOf("uri" to soundUri, "label" to soundLabel)
            ActionType.SPEAK_TEXT, ActionType.SHOW_NOTIFICATION ->
                mapOf("text" to (textInput?.text?.toString()?.trim() ?: ""))
            ActionType.SET_VOLUME ->
                mapOf("percent" to (volumeSeek?.progress ?: 50).toString())
        }

        val name = nameInput.text.toString().trim()
            .ifBlank { editing?.name ?: trigger.label }

        val macro = Macro(
            id = editing?.id ?: MacroStore.newId(),
            name = name,
            enabled = editing?.enabled ?: true,
            triggerType = trigger,
            triggerParams = triggerParams,
            actionType = action,
            actionParams = actionParams
        )
        store.upsert(macro)

        // Home Wi-Fi needs location permission to read the SSID; ask only now,
        // only when that trigger was actually configured.
        if (trigger == TriggerType.WIFI_HOME && triggerParams["ssid"].orEmpty().isNotBlank() &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            locationPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        AlarmScheduler.scheduleAll(this)
        AutomationService.start(this)
        Toast.makeText(this, "Saved “${macro.name}”", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun displayName(uri: Uri): String {
        var name = ""
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = cursor.getString(idx) ?: ""
            }
        } catch (_: Exception) {
        } finally {
            cursor?.close()
        }
        return name
    }

    companion object {
        const val EXTRA_MACRO_ID = "macro_id"
    }
}
