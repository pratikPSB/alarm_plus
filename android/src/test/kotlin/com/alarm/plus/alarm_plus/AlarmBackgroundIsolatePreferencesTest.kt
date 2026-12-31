package com.psb.alarm_plus

import android.content.SharedPreferences
import com.psb.alarm_plus.runtime.background.longOrNull
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class AlarmBackgroundIsolatePreferencesTest {
    private fun prefs(vararg values: Pair<String, Long>): SharedPreferences {
        val stored = mapOf(*values)
        return Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "contains" -> args[0] in stored
                "getLong" -> stored[args[0]] ?: args[1]
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    @Test
    fun longOrNull_keepsANegativeCallbackHandle() {
        assertEquals(-4304880508809488075L, prefs("h" to -4304880508809488075L).longOrNull("h"))
    }

    @Test
    fun longOrNull_isNullWithoutAValue() {
        assertNull(prefs().longOrNull("h"))
    }
}
