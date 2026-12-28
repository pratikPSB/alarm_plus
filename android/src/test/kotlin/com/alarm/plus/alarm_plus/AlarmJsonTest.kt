package com.psb.alarm_plus

import com.psb.alarm_plus.core.AlarmJson
import kotlin.test.Test
import kotlin.test.assertEquals

internal class AlarmJsonTest {
    private val storedMeta = AlarmJson.toJson(
        mapOf(
            "source" to "receiver",
            "notificationSettings" to mapOf(
                "title" to "Home",
                "soundAsset" to "assets/tone.mp3",
                "volumeSettings" to mapOf("volume" to 1.0, "fadeDurationMs" to 5000)
            )
        )
    )

    @Test
    fun withNotificationSettings_keepsSettingsThroughTriggerAndSnooze() {
        val triggered = AlarmJson.withNotificationSettings(storedMeta, mapOf("source" to "receiver"))
        val snoozed = AlarmJson.withNotificationSettings(
            AlarmJson.toJson(triggered),
            mapOf("snoozeMinutes" to 10)
        )

        val settings = snoozed["notificationSettings"] as Map<*, *>
        assertEquals("Home", settings["title"])
        assertEquals("assets/tone.mp3", settings["soundAsset"])
        assertEquals(
            5000L,
            ((settings["volumeSettings"] as Map<*, *>)["fadeDurationMs"] as Number).toLong()
        )
        assertEquals(setOf("snoozeMinutes", "notificationSettings"), snoozed.keys)
    }

    @Test
    fun withNotificationSettings_returnsMetaWhenNothingWasStored() {
        val meta = mapOf<String, Any?>("source" to "receiver")
        assertEquals(meta, AlarmJson.withNotificationSettings(null, meta))
        assertEquals(meta, AlarmJson.withNotificationSettings("not json", meta))
    }
}
