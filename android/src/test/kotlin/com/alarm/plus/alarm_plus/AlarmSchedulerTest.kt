package com.psb.alarm_plus

import com.psb.alarm_plus.core.AlarmConstants
import com.psb.alarm_plus.core.isAwaitingTrigger
import com.psb.alarm_plus.data.AlarmEntity
import kotlin.test.Test
import kotlin.test.assertFalse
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
}
