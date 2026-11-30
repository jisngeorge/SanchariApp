package com.sanchari.bus.ui.helper

import com.sanchari.bus.R
import org.junit.Assert.assertEquals
import org.junit.Test

class BusTypePresentationTest {
    @Test
    fun normalizedBusTypesUseTheirExistingSearchIcons() {
        val icons = mapOf(
            "Ordinary" to R.drawable.ic_bus_ordinary,
            "City Service" to R.drawable.ic_bus_city_service,
            "Limited Stop" to R.drawable.ic_bus_limited_stop,
            "Fast Passenger" to R.drawable.ic_bus_fast,
            "Superfast" to R.drawable.ic_bus_superfast,
            "Express" to R.drawable.ic_bus_express,
            "Super Deluxe" to R.drawable.ic_bus_deluxe,
            "Minnal" to R.drawable.ic_bus_minnal,
            "Town to Town" to R.drawable.ic_bus_town_to_town
        )
        icons.forEach { (type, icon) ->
            assertEquals(icon, BusTypePresentation.forType("  ${type.lowercase()}  ").icon)
        }
        assertEquals(R.drawable.ic_bus_placeholder, BusTypePresentation.forType("Unknown").icon)
        assertEquals(R.string.label_bus_ls, BusTypePresentation.forType("Limited Stop").label)
        assertEquals(R.string.label_bus_unspecified, BusTypePresentation.forType("").label)
    }
}
