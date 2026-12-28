package com.psb.alarm_plus.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.psb.alarm_plus.core.AlarmLog
import com.psb.alarm_plus.core.AlarmScheduler
import com.psb.alarm_plus.data.AlarmRepository
import java.util.concurrent.Executors

class AlarmBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()
        executor.execute {
            try {
                AlarmScheduler(context).rescheduleAll(
                    repository = AlarmRepository.getInstance(context),
                    hasProcessRestarted = intent.action in RESTART_ACTIONS
                )
                AlarmLog.i("boot", "Rescheduled alarms after ${intent.action}")
            } catch (error: Throwable) {
                AlarmLog.e("boot", "Failed to reschedule alarms", error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val RESTART_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )
        private val executor = Executors.newSingleThreadExecutor()
    }
}
