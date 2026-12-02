package com.sanchari.bus.data.local

import android.content.Context
import androidx.core.content.edit
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.data.model.EditorStopOption

class BusStandPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("BusStandPrefs", Context.MODE_PRIVATE)

    val stand: EditorStopOption?
        get() {
            if (!preferences.contains("stop_id")) return null
            val name = preferences.getString("stop_name", null) ?: return null
            return EditorStopOption(preferences.getInt("stop_id", 0), name)
        }

    fun selectStand(stop: EditorStopOption) {
        preferences.edit { putInt("stop_id", stop.id).putString("stop_name", stop.name) }
    }

    var departureWindow: Int
        get() = readWindow("departure_window")
        set(value) {
            require(value in BusStandSchedule.MIN_WINDOW..BusStandSchedule.MAX_WINDOW)
            preferences.edit { putInt("departure_window", value) }
        }

    var arrivalWindow: Int
        get() = readWindow("arrival_window")
        set(value) {
            require(value in BusStandSchedule.MIN_WINDOW..BusStandSchedule.MAX_WINDOW)
            preferences.edit { putInt("arrival_window", value) }
        }

    var showSeconds: Boolean
        get() = preferences.getBoolean("show_seconds", true)
        set(value) { preferences.edit { putBoolean("show_seconds", value) } }

    private fun readWindow(key: String): Int {
        val saved = preferences.getInt(key, 5)
        val bounded = saved.coerceIn(BusStandSchedule.MIN_WINDOW, BusStandSchedule.MAX_WINDOW)
        if (saved != bounded) preferences.edit { putInt(key, bounded) }
        return bounded
    }
}
