package com.sanchari.bus.ui.helper

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.RouteResultsManager

object BusTypePresentation {
    data class Appearance(@DrawableRes val icon: Int, @StringRes val label: Int)

    fun forType(type: String): Appearance = when (RouteResultsManager.busTypeKey(type)) {
        "ORDINARY" -> Appearance(R.drawable.ic_bus_ordinary, R.string.label_bus_ordinary)
        "CITY SERVICE" -> Appearance(R.drawable.ic_bus_city_service, R.string.label_bus_city_service)
        "LIMITED STOP" -> Appearance(R.drawable.ic_bus_limited_stop, R.string.label_bus_ls)
        "FAST PASSENGER" -> Appearance(R.drawable.ic_bus_fast, R.string.label_bus_fast)
        "SUPERFAST" -> Appearance(R.drawable.ic_bus_superfast, R.string.label_bus_superfast)
        "EXPRESS" -> Appearance(R.drawable.ic_bus_express, R.string.label_bus_express)
        "SUPER DELUXE" -> Appearance(R.drawable.ic_bus_deluxe, R.string.label_bus_deluxe)
        "MINNAL" -> Appearance(R.drawable.ic_bus_minnal, R.string.label_bus_minnal)
        "TOWN TO TOWN" -> Appearance(R.drawable.ic_bus_town_to_town, R.string.label_bus_town_to_town)
        else -> Appearance(R.drawable.ic_bus_placeholder, R.string.label_bus_unspecified)
    }
}
