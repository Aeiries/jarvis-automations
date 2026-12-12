package io.github.aeiries.automations.ui

import android.Manifest
import android.app.TimePickerDialog
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.data.MacroStore
import io.github.aeiries.automations.engine.AlarmScheduler
import io.github.aeiries.automations.engine.AutomationService
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
import io.github.aeiries.automations.model.MacroAction
import io.github.aeiries.automations.model.TriggerType

class EditMacroActivity : AppCompatActivity() {

    private lateinit var store: MacroStore
    private var editing: Macro? = null

    private lateinit var nameInput: EditText
    private lateinit var triggerSpinner: Spinner
    private lateinit var triggerConfig: LinearLayout
    private lateinit var actionsContainer: LinearLayout

    // ---- trigger working state (views write here via listeners) ----------
    private var timeValue: String = "07:00"
    private var ssidValue: String = ""
    private var deviceValue: String = ""
    private var batteryPercentValue: Int = 20
    private var batteryDirectionValue: String = "below"
    private var windowEnabled: Boolean = false
    private var windowStartValue: String = "22:00"
    private var windowEndValue: String = "05:00"

    // ---- action working state ---------------------------------------------
    private class ActionState(
        var type: ActionType,
        var uri: String = "",
        var label: String = "",
        var text: String = "",
        var percent: Int = 50,
        var stream: String = "media",
        var dndMode: String = "on",
        var pkg: String = "",
        var pkgLabel: String = ""
    )

    private val actionStates = mutableListOf<ActionState>()
    private var pendingSoundState: ActionState? = null

    private val soundPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val state = pendingSoundState
            pendingSoundState = null
            if (uri != null && state != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) { /* some providers don't grant persistable perms */ }
                state.uri = uri.toString()
                state.label = displayName(uri)
                rebuildActions()
            }
        }

    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* saved either way */ }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) showBondedDevicePicker()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_edit)
        // Android 15 draws edge-to-edge: keep content clear of the status
        // and navigation bars (otherwise the Save button hides under them).
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootScroll)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        store = MacroStore(this)

        nameInput = findViewById(R.id.nameInput)
        triggerSpinner = findViewById(R.id.triggerSpinner)
        triggerConfig = findViewById(R.id.triggerConfig)
        actionsContainer = findViewById(R.id.actionsContainer)

        val macroId = intent.getStringExtra(EXTRA_MACRO_ID)
        editing = macroId?.let { store.get(it) }
        editing?.let { macro ->
            nameInput.setText(macro.name)
            timeValue = macro.triggerParams["time"] ?: "07:00"
            ssidValue = macro.triggerParams["ssid"].orEmpty()
            deviceValue = macro.triggerParams["device"].orEmpty()
            batteryPercentValue = macro.triggerParams["percent"]?.toIntOrNull() ?: 20
            batteryDirectionValue = macro.triggerParams["direction"] ?: "below"
            val ws = macro.triggerParams["windowStart"].orEmpty()
            val we = macro.triggerParams["windowEnd"].orEmpty()
            if (ws.isNotBlank() && we.isNotBlank()) {
                windowEnabled = true
                windowStartValue = ws
                windowEndValue = we
            }
            macro.actions.forEach { action ->
                actionStates.add(
                    ActionState(
                        type = action.type,
                        uri = action.params["uri"].orEmpty(),
                        label = action.params["label"].orEmpty(),
                        text = action.params["text"].orEmpty(),
                        percent = action.params["percent"]?.toIntOrNull() ?: 50,
                        stream = action.params["stream"] ?: "media",
                        dndMode = action.params["mode"] ?: "on",
                        pkg = action.params["package"].orEmpty(),
                        pkgLabel = action.params["label"].orEmpty()
                    )
                )
            }
        }
        if (actionStates.isEmpty()) {
            actionStates.add(ActionState(ActionType.PLAY_SOUND))
        }

        triggerSpinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            TriggerType.entries.map { it.label }
        )
        editing?.let {
            triggerSpinner.setSelection(TriggerType.entries.indexOf(it.triggerType))
        }
        triggerSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                rebuildTriggerConfig()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<Button>(R.id.btnAddAction).setOnClickListener {
            actionStates.add(ActionState(ActionType.SPEAK_TEXT))
            rebuildActions()
        }

        rebuildTriggerConfig()
        rebuildActions()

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

    // ---- shared view helpers ------------------------------------------------

    private fun note(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, 12, 0, 0)
    }

    private fun textField(hint: String, initial: String, onChange: (String) -> Unit): EditText {
        val input = EditText(this).apply {
            this.hint = hint
            setText(initial)
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                onChange(s?.toString()?.trim() ?: "")
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        return input
    }

    private fun timeButton(label: String, value: String, onPick: (String) -> Unit): Button {
        val button = Button(this)
        fun render() {
            button.text = "$label: $value"
        }
        render()
        button.setOnClickListener {
            val parts = value.split(":")
            val hour = parts.getOrNull(0)?.toIntOrNull() ?: 7
            val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
            TimePickerDialog(this, { _, h, m ->
                onPick(String.format("%02d:%02d", h, m))
            }, hour, minute, true).show()
        }
        return button
    }

    private fun percentSeek(initial: Int, labelPrefix: String, onChange: (Int) -> Unit): LinearLayout {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val label = TextView(this).apply { text = "$labelPrefix: $initial%" }
        val seek = SeekBar(this).apply {
            max = 100
            progress = initial
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    label.text = "$labelPrefix: $value%"
                    onChange(value)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        }
        wrap.addView(label)
        wrap.addView(seek)
        return wrap
    }

    private fun choiceSpinner(options: List<String>, selected: Int, onSelect: (Int) -> Unit): Spinner {
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, options
        )
        spinner.setSelection(selected)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                onSelect(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return spinner
    }

    // ---- trigger config ------------------------------------------------------

    private fun selectedTrigger(): TriggerType =
        TriggerType.entries[triggerSpinner.selectedItemPosition]

    private fun rebuildTriggerConfig() {
        triggerConfig.removeAllViews()
        when (selectedTrigger()) {
            TriggerType.TIME_OF_DAY -> {
                triggerConfig.addView(timeButton("Time", timeValue) { picked ->
                    timeValue = picked
                    rebuildTriggerConfig()
                })
                triggerConfig.addView(note("Fires once a day at this time. If Android asks, allow “exact alarms” for on-the-dot timing; otherwise it may drift a few minutes."))
            }
            TriggerType.WIFI_HOME -> {
                triggerConfig.addView(textField("Home Wi-Fi name (SSID)", ssidValue) { ssidValue = it })
                triggerConfig.addView(note("Android only reveals the Wi-Fi name to apps with location permission, so Jarvis Automations will ask for it when you save. Without it, this trigger simply won't fire — everything else still works."))
            }
            TriggerType.WIFI_LEFT -> {
                triggerConfig.addView(textField("Wi-Fi name to watch (blank = any)", ssidValue) { ssidValue = it })
                triggerConfig.addView(note("Fires when the phone leaves that network — walking out of the house, for example. Leave the name blank to fire when leaving any Wi-Fi. Matching a specific name needs the same location permission as the home Wi-Fi trigger."))
            }
            TriggerType.BATTERY_LEVEL -> {
                triggerConfig.addView(percentSeek(batteryPercentValue, "Battery level") { batteryPercentValue = it })
                triggerConfig.addView(
                    choiceSpinner(
                        listOf("Falls to this level", "Rises to this level"),
                        if (batteryDirectionValue == "above") 1 else 0
                    ) { pos -> batteryDirectionValue = if (pos == 1) "above" else "below" }
                )
            }
            TriggerType.BLUETOOTH_CONNECTED -> {
                triggerConfig.addView(textField("Device name (blank = any device)", deviceValue) { deviceValue = it })
                val pickButton = Button(this).apply {
                    text = "Pick from paired devices…"
                    setOnClickListener { pickBondedDevice() }
                }
                triggerConfig.addView(pickButton)
                triggerConfig.addView(note("Tip: leave the name blank and every Bluetooth connection fires this — including a watch. For Car mode, pick the car's Bluetooth name so only the car triggers it. Reading device names needs the Bluetooth permission (setup card on the main screen)."))
            }
            TriggerType.HEADSET_PLUGGED ->
                triggerConfig.addView(note("Fires when wired headphones (or a wired headset) are plugged in."))
            TriggerType.BATTERY_FULL ->
                triggerConfig.addView(note("Fires once when the battery reaches 100% while charging."))
            TriggerType.BOOT ->
                triggerConfig.addView(note("Fires shortly after the phone finishes starting up."))
            else -> { /* no trigger-specific configuration */ }
        }
        rebuildWindowConfig()
    }

    private fun rebuildWindowConfig() {
        val check = CheckBox(this).apply {
            text = "Only run during certain hours"
            isChecked = windowEnabled
            setPadding(0, 24, 0, 0)
            setOnCheckedChangeListener { _, checked ->
                windowEnabled = checked
                rebuildTriggerConfig()
            }
        }
        triggerConfig.addView(check)
        if (windowEnabled) {
            triggerConfig.addView(timeButton("From", windowStartValue) { picked ->
                windowStartValue = picked
                rebuildTriggerConfig()
            })
            triggerConfig.addView(timeButton("Until", windowEndValue) { picked ->
                windowEndValue = picked
                rebuildTriggerConfig()
            })
            triggerConfig.addView(note("Example: Bedtime uses 22:00–05:00, so plugging in during the day does nothing."))
        }
    }

    private fun pickBondedDevice() {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        showBondedDevicePicker()
    }

    private fun showBondedDevicePicker() {
        val names = try {
            BluetoothAdapter.getDefaultAdapter()?.bondedDevices
                ?.mapNotNull { it.name?.trim()?.takeIf { name -> name.isNotEmpty() } }
                ?.sorted()
                ?: emptyList()
        } catch (e: SecurityException) {
            emptyList()
        }
        if (names.isEmpty()) {
            Toast.makeText(this, "No paired devices found — type the name instead.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Paired devices")
            .setItems(names.toTypedArray()) { _, which ->
                deviceValue = names[which]
                rebuildTriggerConfig()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- actions config -------------------------------------------------------

    private fun rebuildActions() {
        actionsContainer.removeAllViews()
        actionStates.forEachIndexed { index, state ->
            actionsContainer.addView(actionRow(index, state))
        }
    }

    private fun actionRow(index: Int, state: ActionState): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 10, 0, 10)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val spinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            adapter = ArrayAdapter(
                this@EditMacroActivity, android.R.layout.simple_spinner_dropdown_item,
                ActionType.entries.map { it.label }
            )
            setSelection(ActionType.entries.indexOf(state.type))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val picked = ActionType.entries[position]
                    if (picked != state.type) {
                        state.type = picked
                        rebuildActions()
                    }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        header.addView(spinner)
        if (actionStates.size > 1) {
            val remove = Button(this).apply {
                text = "Remove"
                setOnClickListener {
                    actionStates.remove(state)
                    rebuildActions()
                }
            }
            header.addView(remove)
        }
        row.addView(header)

        val config = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        buildActionConfig(state, config)
        row.addView(config)
        return row
    }

    private fun buildActionConfig(state: ActionState, container: LinearLayout) {
        when (state.type) {
            ActionType.PLAY_SOUND -> {
                container.addView(TextView(this).apply {
                    text = when {
                        state.uri.isBlank() -> "No sound chosen yet — this action stays silent until you pick one."
                        state.label.isNotBlank() -> "Sound: ${state.label}"
                        else -> "Sound chosen."
                    }
                })
                container.addView(Button(this).apply {
                    text = "Choose a sound…"
                    setOnClickListener {
                        pendingSoundState = state
                        soundPicker.launch(arrayOf("audio/*"))
                    }
                })
            }
            ActionType.SPEAK_TEXT -> {
                container.addView(textField("Text to speak out loud", state.text) { state.text = it })
                container.addView(note("You can use {time}, {battery} and {date} — Jarvis fills them in when it speaks. Example: “It's {time}, battery at {battery} percent.”"))
            }
            ActionType.SHOW_NOTIFICATION -> {
                container.addView(textField("Notification text", state.text) { state.text = it })
            }
            ActionType.SET_VOLUME -> {
                container.addView(
                    choiceSpinner(
                        listOf("Media volume", "Ring volume"),
                        if (state.stream == "ring") 1 else 0
                    ) { pos -> state.stream = if (pos == 1) "ring" else "media" }
                )
                container.addView(percentSeek(state.percent, "Volume") { state.percent = it })
            }
            ActionType.SET_DND -> {
                container.addView(
                    choiceSpinner(
                        listOf("Turn Do Not Disturb on", "Turn Do Not Disturb off"),
                        if (state.dndMode == "off") 1 else 0
                    ) { pos -> state.dndMode = if (pos == 1) "off" else "on" }
                )
                container.addView(note("“On” uses priority mode: alarms and priority contacts still get through. Needs the Do Not Disturb access from the setup card on the main screen."))
            }
            ActionType.OPEN_APP -> {
                container.addView(TextView(this).apply {
                    text = if (state.pkg.isBlank()) "No app chosen yet."
                    else "App: ${state.pkgLabel.ifBlank { state.pkg }}"
                })
                container.addView(Button(this).apply {
                    text = "Choose an app…"
                    setOnClickListener { showAppPicker(state) }
                })
            }
        }
    }

    private fun showAppPicker(state: ActionState) {
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .mapNotNull { app ->
                if (pm.getLaunchIntentForPackage(app.packageName) == null) null
                else (app.loadLabel(pm).toString()) to app.packageName
            }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
        if (apps.isEmpty()) {
            Toast.makeText(this, "No launchable apps found.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Choose an app")
            .setItems(apps.map { it.first }.toTypedArray()) { _, which ->
                state.pkgLabel = apps[which].first
                state.pkg = apps[which].second
                rebuildActions()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---- save -------------------------------------------------------------------

    private fun save() {
        val trigger = selectedTrigger()

        val triggerParams = mutableMapOf<String, String>()
        // Keep any params this UI doesn't manage when the trigger is unchanged.
        editing?.takeIf { it.triggerType == trigger }?.let {
            triggerParams.putAll(it.triggerParams)
        }
        when (trigger) {
            TriggerType.TIME_OF_DAY -> triggerParams["time"] = timeValue
            TriggerType.WIFI_HOME, TriggerType.WIFI_LEFT -> triggerParams["ssid"] = ssidValue
            TriggerType.BATTERY_LEVEL -> {
                triggerParams["percent"] = batteryPercentValue.toString()
                triggerParams["direction"] = batteryDirectionValue
            }
            TriggerType.BLUETOOTH_CONNECTED -> triggerParams["device"] = deviceValue
            else -> {}
        }
        if (windowEnabled) {
            triggerParams["windowStart"] = windowStartValue
            triggerParams["windowEnd"] = windowEndValue
        } else {
            triggerParams.remove("windowStart")
            triggerParams.remove("windowEnd")
        }

        val actions = actionStates.map { state ->
            val params = when (state.type) {
                ActionType.PLAY_SOUND -> mapOf("uri" to state.uri, "label" to state.label)
                ActionType.SPEAK_TEXT, ActionType.SHOW_NOTIFICATION -> mapOf("text" to state.text)
                ActionType.SET_VOLUME -> mapOf(
                    "percent" to state.percent.toString(),
                    "stream" to state.stream
                )
                ActionType.SET_DND -> mapOf("mode" to state.dndMode)
                ActionType.OPEN_APP -> mapOf("package" to state.pkg, "label" to state.pkgLabel)
            }
            MacroAction(state.type, params)
        }

        val name = nameInput.text.toString().trim()
            .ifBlank { editing?.name ?: trigger.label }

        val macro = Macro(
            id = editing?.id ?: MacroStore.newId(),
            name = name,
            enabled = editing?.enabled ?: true,
            triggerType = trigger,
            triggerParams = triggerParams,
            actions = actions
        )
        store.upsert(macro)

        // Wi-Fi-name triggers need location permission for Android to reveal
        // the SSID; ask only now, only when one was actually configured.
        if ((trigger == TriggerType.WIFI_HOME || trigger == TriggerType.WIFI_LEFT) &&
            triggerParams["ssid"].orEmpty().isNotBlank() &&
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
