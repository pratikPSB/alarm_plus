package com.psb.alarm_plus.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper

internal object AlarmPreview {
    private val handler = Handler(Looper.getMainLooper())
    private var player: AlarmPlayer? = null

    /** Returns false while an alarm is ringing. */
    @Synchronized
    fun start(context: Context, settings: Map<String, Any?>?, durationMs: Long): Boolean {
        stop()
        if (AlarmRingingService.isRunning) return false
        val preview = AlarmPlayer(context).also { player = it }
        try {
            preview.start(settings)
        } catch (error: Throwable) {
            stop()
            throw error
        }
        handler.postDelayed({ end(preview) }, durationMs)
        return true
    }

    @Synchronized
    private fun end(preview: AlarmPlayer) {
        if (player === preview) stop()
    }

    // The app was killed while it had changed the volume.
    @Synchronized
    fun restoreSystemVolume(context: Context) {
        if (player == null && !AlarmRingingService.isRunning) {
            AlarmPlayer.restoreSystemVolume(context)
        }
    }

    @Synchronized
    fun stop() {
        handler.removeCallbacksAndMessages(null)
        player?.stop()
        player = null
    }
}
