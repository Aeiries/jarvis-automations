package io.github.aeiries.automations.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.aeiries.automations.R
import io.github.aeiries.automations.model.ActionType
import io.github.aeiries.automations.model.Macro
import java.util.Locale

/** Runs a macro's action. Every failure path is a quiet no-op — never a crash. */
class ActionExecutor(private val context: Context) {

    private val appContext = context.applicationContext
    private val players = mutableListOf<MediaPlayer>()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingSpeech = mutableListOf<String>()

    fun run(macro: Macro) {
        try {
            when (macro.actionType) {
                ActionType.PLAY_SOUND -> playSound(macro.actionParams["uri"].orEmpty())
                ActionType.SPEAK_TEXT -> speak(macro.actionParams["text"].orEmpty())
                ActionType.SHOW_NOTIFICATION -> notify(macro)
                ActionType.SET_VOLUME -> setVolume(macro.actionParams["percent"]?.toIntOrNull() ?: 50)
            }
        } catch (e: Exception) {
            // A broken macro must never take the engine down with it.
        }
    }

    private fun playSound(uriString: String) {
        if (uriString.isBlank()) return // No file chosen yet: silent no-op by design.
        val player = MediaPlayer()
        players.add(player)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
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

    private fun speak(text: String) {
        if (text.isBlank()) return
        val engine = tts
        if (engine != null && ttsReady) {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "macro-${System.currentTimeMillis()}")
            return
        }
        pendingSpeech.add(text)
        if (engine == null) {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true
                    tts?.language = Locale.getDefault()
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

    private fun notify(macro: Macro) {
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
        val text = macro.actionParams["text"].orEmpty().ifBlank { macro.name }
        val notification = NotificationCompat.Builder(appContext, ACTION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bolt)
            .setContentTitle(macro.name)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        manager.notify(macro.id.hashCode(), notification)
    }

    private fun setVolume(percent: Int) {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = (max * percent.coerceIn(0, 100)) / 100
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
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
