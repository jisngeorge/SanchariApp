package com.sanchari.bus.data.local

import android.content.Context
import androidx.core.content.edit
import com.sanchari.bus.data.manager.RouteResultsManager.SortOrder

class BusSearchPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("BusSearchPrefs", Context.MODE_PRIVATE)

    var nextDeparturesFirst: Boolean
        get() = preferences.getBoolean("next_departures_first", false)
        set(value) { preferences.edit { putBoolean("next_departures_first", value) } }

    val defaultSortOrder: SortOrder
        get() = if (nextDeparturesFirst) SortOrder.NEXT_DEPARTURE else SortOrder.DEPARTURE_TIME
}
