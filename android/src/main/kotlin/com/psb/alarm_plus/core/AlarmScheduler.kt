package com.psb.alarm_plus.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.psb.alarm_plus.data.AlarmEntity
import com.psb.alarm_plus.data.AlarmRepository
import com.psb.alarm_plus.runtime.AlarmRingingService
import com.psb.alarm_plus.runtime.AlarmTriggerReceiver
import java.time.ZoneId

class AlarmScheduler(private val context: Context) {
    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    fun schedule(entity: AlarmEntity) {
        val pendingIntent = buildTriggerPendingIntent(entity)
        val triggerAtMs = entity.scheduledTimeUtcMs
        try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMs,
                pendingIntent
            )
            AlarmLog.i(
                "schedule",
                "Scheduled id=${entity.id} at=$triggerAtMs status=${entity.status}"
            )
        } catch (error: Throwable) {
            AlarmLog.e("schedule", "setExactAndAllowWhileIdle failed id=${entity.id}", error)
            throw error
        }
    }

    fun cancel(id: String) {
        val pendingIntent = buildTriggerPendingIntent(id = id)
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()
        AlarmLog.i("schedule", "Cancelled id=$id")
    }

    fun rescheduleAll(
        repository: AlarmRepository,
        hasProcessRestarted: Boolean,
        includeOverdue: Boolean = true
    ) = synchronized(LOCK) {
        val nowMs = System.currentTimeMillis()
        val isInterrupted = hasProcessRestarted && !AlarmRingingService.isRunning
        for (alarm in repository.getAll()) {
            try {
                val nextAtMs = alarm.nextOccurrenceAtMs(nowMs, isInterrupted)
                when {
                    nextAtMs != null -> scheduleAt(nextAtMs, alarm, repository)
                    alarm.isAwaitingTrigger() -> when {
                        includeOverdue || alarm.scheduledTimeUtcMs > nowMs -> schedule(alarm)
                        nowMs - alarm.scheduledTimeUtcMs > DUE_GRACE_MS ->
                            moveToNextOccurrence(alarm, repository)
                    }
                    alarm.status == AlarmConstants.STATUS_TRIGGERED ->
                        if (isInterrupted) {
                            repository.markStopped(alarm.id)
                        } else {
                            bookNextOccurrence(alarm)
                        }
                }
            } catch (error: Throwable) {
                AlarmLog.e("schedule", "Reschedule failed id=${alarm.id}", error)
            }
        }
        AlarmLog.i("schedule", "Rescheduled alarms")
    }

    // Leaves the ringing alarm's record alone.
    fun bookNextOccurrence(alarm: AlarmEntity) {
        val nextAtMs = alarm.followingOccurrenceAtMs(System.currentTimeMillis()) ?: return
        schedule(alarm.copy(scheduledTimeUtcMs = nextAtMs, retryCount = 0))
    }

    fun moveToNextOccurrence(alarm: AlarmEntity, repository: AlarmRepository) {
        val nextAtMs = alarm.followingOccurrenceAtMs(System.currentTimeMillis()) ?: return
        scheduleAt(nextAtMs, alarm, repository)
    }

    private fun scheduleAt(atMs: Long, alarm: AlarmEntity, repository: AlarmRepository) {
        schedule(
            repository.upsertScheduled(
                id = alarm.id,
                scheduledTimeUtcMs = atMs,
                scheduledTimeLocalIso = AlarmRepository.localIsoFromUtcMillis(atMs),
                payloadJson = alarm.payloadJson,
                platformMeta = AlarmJson.withAlarmSettings(alarm.platformMetaJson)
            )
        )
    }

    private fun buildTriggerPendingIntent(entity: AlarmEntity): PendingIntent {
        return buildTriggerPendingIntent(
            id = entity.id,
            payloadJson = entity.payloadJson,
            scheduledUtcMs = entity.scheduledTimeUtcMs,
            scheduledLocalIso = entity.scheduledTimeLocalIso,
            retryCount = entity.retryCount
        )
    }

    private fun buildTriggerPendingIntent(
        id: String,
        payloadJson: String? = null,
        scheduledUtcMs: Long = 0L,
        scheduledLocalIso: String = "",
        retryCount: Int = 0
    ): PendingIntent {
        val intent = Intent(context, AlarmTriggerReceiver::class.java).apply {
            action = AlarmConstants.ACTION_TRIGGER
            putExtra(AlarmConstants.EXTRA_ALARM_ID, id)
            putExtra(AlarmConstants.EXTRA_PAYLOAD_JSON, payloadJson)
            putExtra(AlarmConstants.EXTRA_SCHEDULED_UTC_MS, scheduledUtcMs)
            putExtra(AlarmConstants.EXTRA_SCHEDULED_LOCAL_ISO, scheduledLocalIso)
            putExtra(AlarmConstants.EXTRA_RETRY_COUNT, retryCount)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(
            context,
            AlarmIds.requestCodeFor(id),
            intent,
            flags
        )
    }

    fun canScheduleExactAlarms(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
    }

    companion object {
        internal val LOCK = Any()
        private const val DUE_GRACE_MS = 60_000L
    }
}

internal fun AlarmEntity.isAwaitingTrigger(): Boolean = when (status) {
    AlarmConstants.STATUS_SCHEDULED, AlarmConstants.STATUS_SNOOZED -> true
    AlarmConstants.STATUS_ERROR -> nextRetryAtMs != null
    else -> false
}

internal fun AlarmEntity.nextOccurrenceAtMs(
    nowMs: Long,
    hasProcessRestarted: Boolean,
    zone: ZoneId = ZoneId.systemDefault()
): Long? {
    val timeOfDay = AlarmTimeOfDay.fromMeta(platformMetaJson) ?: return null
    val needsNext = when (status) {
        AlarmConstants.STATUS_SCHEDULED -> scheduledTimeUtcMs > nowMs
        AlarmConstants.STATUS_TRIGGERED -> timeOfDay.repeats && hasProcessRestarted
        AlarmConstants.STATUS_STOPPED, AlarmConstants.STATUS_ERROR ->
            timeOfDay.repeats && nextRetryAtMs == null
        else -> false
    }
    return if (needsNext) timeOfDay.nextTriggerAtMs(nowMs, zone) else null
}

internal fun AlarmEntity.followingOccurrenceAtMs(
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault()
): Long? {
    val timeOfDay = AlarmTimeOfDay.fromMeta(platformMetaJson)?.takeIf { it.repeats } ?: return null
    // The clock may be set back a little while the alarm rings.
    val hasClockMovedBack = scheduledTimeUtcMs - nowMs in 0..60_000
    return timeOfDay.nextTriggerAtMs(if (hasClockMovedBack) scheduledTimeUtcMs else nowMs, zone)
}
