package com.psb.alarm_plus.runtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.edit
import com.psb.alarm_plus.core.AlarmConstants
import com.psb.alarm_plus.core.AlarmLog
import io.flutter.FlutterInjector
import kotlin.math.roundToInt

internal class AlarmPlayer(private val context: Context) {
    private val flutterLoader = FlutterInjector.instance().flutterLoader()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null

    val sound: Any?
        get() = mediaPlayer

    @Synchronized
    @Suppress("UNCHECKED_CAST")
    fun start(settings: Map<String, Any?>?) {
        stop()
        val player = MediaPlayer()
        mediaPlayer = player
        prepare(player, settings?.get("soundAsset") as? String)
        applyVolume(player, settings?.get("volumeSettings") as? Map<String, Any?>)
        applyVibration(settings?.get("vibrationSettings") as? Map<String, Any?>)
        player.start()
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (mediaPlayer != null) restoreSystemVolume(context)

        try {
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null

        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
        vibrator = null
    }

    private fun prepare(player: MediaPlayer, soundAsset: String?) {
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        player.isLooping = true

        var sourceSet = false
        if (!soundAsset.isNullOrEmpty()) {
            try {
                val assetKey = flutterLoader.getLookupKeyForAsset(soundAsset)
                context.assets.openFd(assetKey).use { fd ->
                    player.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                }
                sourceSet = true
            } catch (e: Exception) {
                AlarmLog.e("player", "Failed to load custom sound, falling back to default", e)
            }
        }
        if (!sourceSet) {
            val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player.setDataSource(context, defaultUri)
        }

        player.prepare()
    }

    private fun applyVolume(player: MediaPlayer, settings: Map<String, Any?>?) {
        val volume = (settings?.get("volume") as? Number)?.toFloat()
        val fadeDurationMs = (settings?.get("fadeDurationMs") as? Number)?.toLong()
        @Suppress("UNCHECKED_CAST")
        val fadeSteps = settings?.get("fadeSteps") as? List<Map<String, Any?>>
        val volumeEnforced = settings?.get("volumeEnforced") as? Boolean ?: false

        if (volume != null || volumeEnforced) {
            rememberSystemVolume()
            setSystemVolume(volume ?: 1f)
        }

        // The volume itself is set on the system, so the player only fades.
        if (!fadeSteps.isNullOrEmpty()) {
            player.setVolume(0f, 0f)
            fadeSteps.sortedBy { (it["atMs"] as? Number)?.toLong() ?: 0L }.forEach { step ->
                val stepVolume = (step["volume"] as? Number)?.toFloat() ?: 1.0f
                val atMs = (step["atMs"] as? Number)?.toLong() ?: 0L
                postWhilePlaying(player, atMs) { player.setVolume(stepVolume, stepVolume) }
            }
        } else if (fadeDurationMs != null && fadeDurationMs > 0) {
            player.setVolume(0f, 0f)
            fade(player, SystemClock.elapsedRealtime(), fadeDurationMs)
        }

        if (volumeEnforced) enforce(player, volume ?: 1f)
    }

    private fun fade(player: MediaPlayer, startedAtMs: Long, durationMs: Long) {
        postWhilePlaying(player, 50) {
            val elapsedMs = SystemClock.elapsedRealtime() - startedAtMs
            val current = (elapsedMs.toFloat() / durationMs).coerceAtMost(1f)
            player.setVolume(current, current)
            if (current < 1f) fade(player, startedAtMs, durationMs)
        }
    }

    private fun enforce(player: MediaPlayer, volume: Float) {
        postWhilePlaying(player, 1000) {
            setSystemVolume(volume)
            enforce(player, volume)
        }
    }

    // A callback that is already running can't be removed, so it checks again.
    private fun postWhilePlaying(player: MediaPlayer, delayMs: Long, block: () -> Unit) {
        handler.postDelayed({
            synchronized(this) { if (mediaPlayer === player) block() }
        }, delayMs)
    }

    // Kept on disk, so that it comes back even if the app is killed.
    private fun rememberSystemVolume() {
        val prefs = prefs(context)
        if (prefs.contains(PREF_SYSTEM_VOLUME)) return
        prefs.edit(commit = true) {
            putInt(PREF_SYSTEM_VOLUME, audioManager.getStreamVolume(AudioManager.STREAM_ALARM))
        }
    }

    private fun setSystemVolume(volume: Float) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val target = (volume * max).roundToInt().coerceIn(1, max)
        if (audioManager.getStreamVolume(AudioManager.STREAM_ALARM) != target) {
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
        }
    }

    private fun applyVibration(settings: Map<String, Any?>?) {
        val enabled = settings?.get("enabled") as? Boolean ?: true
        if (!enabled) return

        val preset = settings?.get("preset") as? String ?: "medium"
        val continuous = settings?.get("continuous") as? Boolean ?: true
        @Suppress("UNCHECKED_CAST")
        val customPattern = settings?.get("customPattern") as? List<Number>

        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                .defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator = v

        val pattern = when (preset) {
            "custom" -> {
                if (!customPattern.isNullOrEmpty()) {
                    customPattern.map { it.toLong() }.toLongArray()
                } else {
                    longArrayOf(0, 500, 500, 500) // fallback to medium
                }
            }
            "strong" -> longArrayOf(0, 1000, 200, 1000)
            "light" -> longArrayOf(0, 200, 500, 200)
            "heartbeat" -> longArrayOf(0, 100, 100, 100, 500, 100, 100, 100)
            else -> longArrayOf(0, 500, 500, 500) // medium
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(VibrationEffect.createWaveform(pattern, if (continuous) 0 else -1))
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(pattern, if (continuous) 0 else -1)
        }
    }

    companion object {
        private const val PREF_SYSTEM_VOLUME = "system_alarm_volume"

        private fun prefs(context: Context) =
            context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)

        fun restoreSystemVolume(context: Context) {
            val prefs = prefs(context)
            if (!prefs.contains(PREF_SYSTEM_VOLUME)) return
            val volume = prefs.getInt(PREF_SYSTEM_VOLUME, 0)
            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
            prefs.edit { remove(PREF_SYSTEM_VOLUME) }
        }
    }
}
