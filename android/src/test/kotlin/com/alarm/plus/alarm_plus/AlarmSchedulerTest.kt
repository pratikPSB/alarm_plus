package com.psb.alarm_plus

import com.psb.alarm_plus.core.AlarmConstants
import com.psb.alarm_plus.core.AlarmJson
import com.psb.alarm_plus.core.autoSnoozeAtMs
import com.psb.alarm_plus.core.isAwaitingTrigger
import com.psb.alarm_plus.core.snoozeMinutes
import com.psb.alarm_plus.data.AlarmEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class AlarmSchedulerTest {
    private fun alarm(status: String, nextRetryAtMs: Long? = null) = AlarmEntity(
        id = "1",
        scheduledTimeUtcMs = 0,
        scheduledTimeLocalIso = "",
        payloadJson = null,
        status = status,
        createdAtMs = 0,
        updatedAtMs = 0,
        lastTriggeredAtMs = null,
        lastDriftMs = null,
        retryCount = 0,
        nextRetryAtMs = nextRetryAtMs,
        platformMetaJson = null
    )

    @Test
    fun isAwaitingTrigger_includesScheduledSnoozedAndPendingRetry() {
        assertTrue(alarm(AlarmConstants.STATUS_SCHEDULED).isAwaitingTrigger())
        assertTrue(alarm(AlarmConstants.STATUS_SNOOZED).isAwaitingTrigger())
        assertTrue(alarm(AlarmConstants.STATUS_ERROR, nextRetryAtMs = 1).isAwaitingTrigger())
    }

    @Test
    fun isAwaitingTrigger_excludesFinishedAlarms() {
        assertFalse(alarm(AlarmConstants.STATUS_ERROR).isAwaitingTrigger())
        assertFalse(alarm(AlarmConstants.STATUS_TRIGGERED).isAwaitingTrigger())
        assertFalse(alarm(AlarmConstants.STATUS_STOPPED).isAwaitingTrigger())
        assertFalse(alarm(AlarmConstants.STATUS_CANCELED).isAwaitingTrigger())
    }

    private fun ringing(settings: Map<String, Any?>, triggeredAtMs: Long? = 1_000L) =
        alarm(AlarmConstants.STATUS_TRIGGERED).copy(
            lastTriggeredAtMs = triggeredAtMs,
            platformMetaJson = AlarmJson.toJson(mapOf("notificationSettings" to settings))
        )

    @Test
    fun autoSnoozeAtMs_isTenMinutesAfterTheRingingEnds() {
        val alarm = ringing(mapOf("ringDurationMs" to 5 * 60_000))
        assertEquals(1_000L + 15 * 60_000L, alarm.autoSnoozeAtMs())
    }

    @Test
    fun autoSnoozeAtMs_followsTheSnoozeDuration() {
        val settings = mapOf("ringDurationMs" to 60_000, "snoozeDurationMs" to 20 * 60_000)
        assertEquals(1_000L + 21 * 60_000L, ringing(settings).autoSnoozeAtMs())
    }

    @Test
    fun snoozeMinutes_isTenByDefaultAndAtLeastOne() {
        assertEquals(10, ringing(emptyMap()).snoozeMinutes())
        assertEquals(5, ringing(mapOf("snoozeDurationMs" to 5 * 60_000)).snoozeMinutes())
        assertEquals(1, ringing(mapOf("snoozeDurationMs" to 10_000)).snoozeMinutes())
    }

    @Test
    fun autoSnoozeAtMs_isNullWhenTheRingingHasNoLimit() {
        assertNull(ringing(emptyMap()).autoSnoozeAtMs())
        assertNull(ringing(mapOf("ringDurationMs" to 0)).autoSnoozeAtMs())
        assertNull(alarm(AlarmConstants.STATUS_TRIGGERED).autoSnoozeAtMs())
    }

    @Test
    fun autoSnoozeAtMs_isNullBeforeTheAlarmHasRung() {
        assertNull(ringing(mapOf("ringDurationMs" to 60_000), null).autoSnoozeAtMs())
    }

    @Test
    fun autoSnoozeAtMs_staysTheSameAfterASnooze() {
        val first = ringing(mapOf("ringDurationMs" to 60_000))
        val meta = AlarmJson.withAlarmSettings(
            first.platformMetaJson,
            mapOf("snoozeMinutes" to 10)
        )
        val again = first.copy(platformMetaJson = AlarmJson.toJson(meta))
        assertEquals(first.autoSnoozeAtMs(), again.autoSnoozeAtMs())
    }
}
