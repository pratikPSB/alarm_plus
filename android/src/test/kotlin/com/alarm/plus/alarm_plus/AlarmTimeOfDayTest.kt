package com.psb.alarm_plus

import com.psb.alarm_plus.core.AlarmConstants
import com.psb.alarm_plus.core.AlarmJson
import com.psb.alarm_plus.core.AlarmTimeOfDay
import com.psb.alarm_plus.core.followingOccurrenceAtMs
import com.psb.alarm_plus.core.nextOccurrenceAtMs
import com.psb.alarm_plus.data.AlarmEntity
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class AlarmTimeOfDayTest {
    private val india = ZoneId.of("Asia/Kolkata")
    private val newYork = ZoneId.of("America/New_York")

    // 2026-12-28 is a Monday.
    private fun at(time: String, zone: ZoneId = india) =
        LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli()

    private fun next(alarm: AlarmTimeOfDay, after: String, zone: ZoneId = india) =
        alarm.nextTriggerAtMs(at(after, zone), zone)

    @Test
    fun once_ringsTodayOrTomorrow() {
        val alarm = AlarmTimeOfDay(7, 30)
        assertEquals(at("2026-12-28T07:30"), next(alarm, "2026-12-28T07:29:59"))
        assertEquals(at("2026-12-29T07:30"), next(alarm, "2026-12-28T07:30"))
    }

    @Test
    fun weekly_picksTheNextSelectedDay() {
        val alarm = AlarmTimeOfDay(7, 30, setOf(1, 5))
        assertEquals(at("2026-12-28T07:30"), next(alarm, "2026-12-28T06:00"))
        assertEquals(at("2027-01-01T07:30"), next(alarm, "2026-12-28T08:00"))
        assertEquals(at("2027-01-04T07:30"), next(alarm, "2027-01-01T07:30"))
    }

    @Test
    fun weekly_withOneDayRingsAgainAWeekLater() {
        val alarm = AlarmTimeOfDay(7, 30, setOf(1))
        assertEquals(at("2027-01-04T07:30"), next(alarm, "2026-12-28T07:30"))
    }

    @Test
    fun keepsTheLocalTimeWhenDaylightSavingStarts() {
        val alarm = AlarmTimeOfDay(7, 0, (1..7).toSet())
        assertEquals(
            at("2027-03-14T07:00", newYork),
            next(alarm, "2027-03-13T07:00", newYork)
        )
    }

    @Test
    fun meta_survivesTheTriggerAndSnoozeUpdates() {
        val alarm = AlarmTimeOfDay(7, 30, setOf(5, 1))
        val stored = AlarmJson.toJson(mapOf(AlarmTimeOfDay.META_KEY to alarm.toMap()))
        val updated = AlarmJson.withAlarmSettings(stored, mapOf("source" to "receiver"))

        assertEquals(alarm, AlarmTimeOfDay.fromMeta(AlarmJson.toJson(updated)))
        assertNull(AlarmTimeOfDay.fromMeta(null))
        assertNull(AlarmTimeOfDay.fromMeta(AlarmJson.toJson(mapOf("source" to "receiver"))))
    }

    private fun entity(
        status: String,
        scheduledAtMs: Long,
        weekdays: Set<Int> = setOf(1),
        nextRetryAtMs: Long? = null
    ) = AlarmEntity(
        id = "1",
        scheduledTimeUtcMs = scheduledAtMs,
        scheduledTimeLocalIso = "",
        payloadJson = null,
        status = status,
        createdAtMs = 0,
        updatedAtMs = 0,
        lastTriggeredAtMs = null,
        lastDriftMs = null,
        retryCount = 0,
        nextRetryAtMs = nextRetryAtMs,
        platformMetaJson = AlarmJson.toJson(
            mapOf(AlarmTimeOfDay.META_KEY to AlarmTimeOfDay(7, 30, weekdays).toMap())
        )
    )

    private fun AlarmEntity.nextAfter(time: String, hasProcessRestarted: Boolean = true) =
        nextOccurrenceAtMs(at(time), hasProcessRestarted, india)

    @Test
    fun reschedule_followsTheLocalTimeAfterATimeZoneChange() {
        val inNewYork = at("2026-12-29T07:30", newYork)
        val once = entity(AlarmConstants.STATUS_SCHEDULED, inNewYork, weekdays = emptySet())
        assertEquals(at("2026-12-29T07:30"), once.nextAfter("2026-12-28T20:00", false))
    }

    @Test
    fun reschedule_keepsAnAlarmThatIsDueOrSnoozed() {
        val due = entity(AlarmConstants.STATUS_SCHEDULED, at("2026-12-28T07:30"))
        assertNull(due.nextAfter("2026-12-28T07:30:01"))

        val snoozed = entity(AlarmConstants.STATUS_SNOOZED, at("2026-12-28T07:40"))
        assertNull(snoozed.nextAfter("2026-12-28T07:35"))

        val retrying = entity(AlarmConstants.STATUS_ERROR, 0, nextRetryAtMs = 1)
        assertNull(retrying.nextAfter("2026-12-28T07:35"))
    }

    @Test
    fun reschedule_movesAnInterruptedWeeklyAlarmToItsNextDay() {
        val nextMonday = at("2027-01-04T07:30")
        for (status in listOf(
            AlarmConstants.STATUS_TRIGGERED,
            AlarmConstants.STATUS_STOPPED,
            AlarmConstants.STATUS_ERROR
        )) {
            val alarm = entity(status, at("2026-12-28T07:30"))
            assertEquals(nextMonday, alarm.nextAfter("2026-12-28T08:00"), status)
        }
    }

    @Test
    fun reschedule_leavesARingingAlarmAloneWhenOnlyTheClockChanged() {
        val ringing = entity(AlarmConstants.STATUS_TRIGGERED, at("2026-12-28T07:30"))
        assertNull(ringing.nextAfter("2026-12-28T07:31", hasProcessRestarted = false))
    }

    @Test
    fun following_skipsTheDayThatJustRangWhenTheClockMovesBack() {
        val ringing = entity(AlarmConstants.STATUS_TRIGGERED, at("2026-12-28T07:30"))
        val nextMonday = at("2027-01-04T07:30")
        assertEquals(nextMonday, ringing.followingOccurrenceAtMs(at("2026-12-28T07:29:58"), india))
        assertEquals(nextMonday, ringing.followingOccurrenceAtMs(at("2026-12-28T07:31"), india))
    }

    @Test
    fun following_ignoresATimeFarInTheFuture() {
        val wrongClock = entity(AlarmConstants.STATUS_TRIGGERED, at("2030-01-07T07:30"))
        assertEquals(
            at("2027-01-04T07:30"),
            wrongClock.followingOccurrenceAtMs(at("2026-12-28T08:00"), india)
        )
    }

    @Test
    fun following_isEmptyForAOneTimeAlarm() {
        val once = entity(AlarmConstants.STATUS_TRIGGERED, 0, weekdays = emptySet())
        assertNull(once.followingOccurrenceAtMs(at("2026-12-28T08:00"), india))
    }

    @Test
    fun reschedule_ignoresCanceledAndFinishedAlarms() {
        val canceled = entity(AlarmConstants.STATUS_CANCELED, 0)
        assertNull(canceled.nextAfter("2026-12-28T08:00"))

        val once = entity(AlarmConstants.STATUS_STOPPED, 0, weekdays = emptySet())
        assertNull(once.nextAfter("2026-12-28T08:00"))
    }
}
