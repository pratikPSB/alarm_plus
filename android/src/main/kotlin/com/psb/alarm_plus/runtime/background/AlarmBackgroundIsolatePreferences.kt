package com.psb.alarm_plus.runtime.background

import android.content.Context
import android.content.SharedPreferences
import com.psb.alarm_plus.core.AlarmConstants
import io.flutter.view.FlutterCallbackInformation

class AlarmBackgroundIsolatePreferences(private val context: Context) {
    private fun prefs() =
        context.getSharedPreferences(AlarmConstants.PREFS_NAME, Context.MODE_PRIVATE)

    fun saveHandles(dispatcherHandle: Long, callbackHandle: Long) {
        prefs().edit()
            .putLong(AlarmConstants.PREF_BG_DISPATCHER_HANDLE, dispatcherHandle)
            .putLong(AlarmConstants.PREF_BG_CALLBACK_HANDLE, callbackHandle)
            .apply()
    }

    fun getCallbackHandle(): Long? = prefs().longOrNull(AlarmConstants.PREF_BG_CALLBACK_HANDLE)

    fun lookupDispatcherHandle(): FlutterCallbackInformation? =
        prefs().longOrNull(AlarmConstants.PREF_BG_DISPATCHER_HANDLE)
            ?.let(FlutterCallbackInformation::lookupCallbackInformation)
}

// A callback handle is a hash, so it can be negative.
internal fun SharedPreferences.longOrNull(key: String): Long? =
    if (contains(key)) getLong(key, 0) else null

