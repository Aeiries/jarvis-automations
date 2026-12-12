package io.github.aeiries.automations.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
import io.github.aeiries.automations.model.MacroAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Runs a macro's actions, in order. Every failure path is a quiet no-op — never a crash. */
class ActionExecutor(private val context: Context) {

    private val appContext = context.applicationContext
    private val players = mutableListOf<MediaPlayer>()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingSpeech = mutableListOf<String>()

    fun run(macro: Macro) {
        macro.actions.forEach { action ->
            try {
                runAction(macro, action)
            } catch (e: Exception) {
                // A broken action must never take the engine (or the
                // remaining actions) down with it.
            }
        }
    }

    private fun runAction(macro: Macro, action: MacroAction) {
        when (action.type) {
            ActionType.PLAY_SOUND -> playSound(action.params["uri"].orEmpty())
            ActionType.SPEAK_TEXT -> speak(expandVariables(action.params["text"].orEmpty()))
            ActionType.SHOW_NOTIFICATION -> notify(macro, action.params["text"].orEmpty())
            ActionType.SET_VOLUME -> setVolume(
                action.params["percent"]?.toIntOrNull() ?: 50,
                action.params["stream"].orEmpty()
            )
            ActionType.SET_DND -> setDoNotDisturb(action.params["mode"] == "on")
            ActionType.OPEN_APP -> openApp(action.params["package"].orEmpty())
        }
    }

    /** Speak/notification text may embed {time}, {battery} and {date}. */
    private fun expandVariables(text: String): String {
        if (!text.contains('{')) return text
        var result = text
        if (result.contains("{time}")) {
            result = result.replace("{time}", SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date()))
        }
        if (result.contains("{date}")) {
            result = result.replace("{date}", SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date()))
        }
        if (result.contains("{battery}")) {
            result = result.replace("{battery}", batteryPercent()?.toString() ?: "unknown")
        }
        return result
    }

    private fun batteryPercent(): Int? {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return level * 100 / scale
    }

    private fun playSound(uriString: String) {
        if (uriString.isBlank()) return // No file chosen yet: silent no-op by design.
        val player = MediaPlayer()
        players.add(player)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    // Notification stream, not media: macro sounds follow
                    // the notification volume, per Dusty's request.
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(appContext, Uri.parse(uriString))
            player.setOnPreparedListener { it.start() }
            player.setOnCompletionListener {
                it.release()
                players.remove(it)
            }
            player.setOnErrorListener { mp, _, _ ->
                mp.release()
                players.remove(mp)
                true
            }
            player.prepareAsync()
        } catch (e: Exception) {
            players.remove(player)
            try { player.release() } catch (_: Exception) {}
        }
    }

    /** Spoken text rides the notification stream too, same as played sounds. */
    private fun notificationSpeechAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun speak(text: String) {
        if (text.isBlank()) return
        val engine = tts
        if (engine != null && ttsReady) {
            engine.setAudioAttributes(notificationSpeechAttributes())
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "macro-${System.currentTimeMillis()}")
            return
        }
        pendingSpeech.add(text)
        if (engine == null) {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.language = Locale.getDefault()
                    tts?.setAudioAttributes(notificationSpeechAttributes())
                    val queued = pendingSpeech.toList()
                    pendingSpeech.clear()
                    queued.forEach {
                        tts?.speak(it, TextToSpeech.QUEUE_ADD, null, "macro-${System.currentTimeMillis()}")
                    }
                } else {
                    pendingSpeech.clear()
                }
            }
        }
    }

    private fun notify(macro: Macro, rawText: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    ACTION_CHANNEL_ID,
                    appContext.getString(R.string.action_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val text = expandVariables(rawText).ifBlank { macro.name }
        val notification = NotificationCompat.Builder(appContext, ACTION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(macro.name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        manager.notify(macro.id.hashCode(), notification)
    }

    private fun setVolume(percent: Int, streamKey: String) {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = if (streamKey == "ring") AudioManager.STREAM_RING else AudioManager.STREAM_MUSIC
        val max = audio.getStreamMaxVolume(stream)
        val target = (max * percent.coerceIn(0, 100)) / 100
        audio.setStreamVolume(stream, target, 0)
    }

    private fun setDoNotDisturb(on: Boolean) {
        val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Without policy access this silently does nothing; the setup card
        // in the app walks the user through granting it.
        if (!manager.isNotificationPolicyAccessGranted) return
        manager.setInterruptionFilter(
            if (on) {
                // Priority mode: alarms and priority contacts still get through.
                NotificationManager.INTERRUPTION_FILTER_PRIORITY
            } else {
                NotificationManager.INTERRUPTION_FILTER_ALL
            }
        )
    }

    private fun openApp(packageName: String) {
        if (packageName.isBlank()) return // No app chosen yet.
        val launch = appContext.packageManager.getLaunchIntentForPackage(packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(launch)
    }

    fun shutdown() {
        players.forEach { try { it.release() } catch (_: Exception) {} }
        players.clear()
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    companion object {
        const val ACTION_CHANNEL_ID = "macro_actions"
    }
}
