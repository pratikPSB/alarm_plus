package com.psb.alarm_plus.core

import java.time.Instant
import java.time.ZoneId

internal data class AlarmTimeOfDay(
    val hour: Int,
    val minute: Int,
    val weekdays: Set<Int> = emptySet()
) {
    init {
        require(hour in 0..23 && minute in 0..59) { "Invalid time $hour:$minute" }
        require(weekdays.all { it in 1..7 }) { "Invalid weekdays $weekdays" }
    }

    val repeats: Boolean get() = weekdays.isNotEmpty()

    fun nextTriggerAtMs(afterMs: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val today = Instant.ofEpochMilli(afterMs).atZone(zone).toLocalDate()
        return (0L..7L).asSequence()
            .map(today::plusDays)
            .filter { !repeats || it.dayOfWeek.value in weekdays }
            .map { it.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() }
            .first { it > afterMs }
    }

    fun toMap(): Map<String, Any?> = mapOf(
        "hour" to hour,
        "minute" to minute,
        "weekdays" to weekdays.sorted()
    )

    companion object {
        const val META_KEY = "timeOfDay"

        fun fromMeta(platformMetaJson: String?): AlarmTimeOfDay? {
            val map = AlarmJson.toMap(platformMetaJson)[META_KEY] as? Map<*, *> ?: return null
            return AlarmTimeOfDay(
                hour = (map["hour"] as? Number)?.toInt() ?: return null,
                minute = (map["minute"] as? Number)?.toInt() ?: return null,
                weekdays = (map["weekdays"] as? List<*>).orEmpty()
                    .mapNotNull { (it as? Number)?.toInt() }
                    .toSet()
            )
        }
    }
}
