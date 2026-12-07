package com.sanchari.bus.ui.activity

import android.content.ClipboardManager
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.openActionBarOverflowOrOptionsMenu
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.material.button.MaterialButton
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatLocalStop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatBookingFileGuideActivityTest {
    @Test
    fun seatHomeOpensGuideFromOverflowWithOutlinedImportButtonAndGreenPlus() {
        ActivityScenario.launch(SeatManagementActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val button = activity.findViewById<MaterialButton>(R.id.importJourney)
                assertTrue(button.strokeWidth > 0)
                assertEquals(ContextCompat.getColor(activity, R.color.action_green),
                    requireNotNull(button.iconTint).defaultColor)
                val manual = activity.findViewById<MaterialButton>(R.id.manualJourney)
                assertEquals(requireNotNull(manual.backgroundTintList).defaultColor,
                    requireNotNull(button.backgroundTintList).defaultColor)
            }
            onView(withText(R.string.seat_file_guide_title)).check(doesNotExist())
            scenario.recreate()
            openActionBarOverflowOrOptionsMenu(InstrumentationRegistry.getInstrumentation().targetContext)
            onView(withText(R.string.seat_file_guide_title)).perform(click())
            onView(withId(R.id.fileGuide)).check(matches(isDisplayed()))
            pressBack()
            onView(withText(R.string.seat_file_guide_title)).check(doesNotExist())
            openActionBarOverflowOrOptionsMenu(InstrumentationRegistry.getInstrumentation().targetContext)
            onView(withText(R.string.seat_file_guide_title)).check(matches(isDisplayed()))
        }
    }

    @Test
    fun guideAndExampleRemainSelectableAndCopyExactlyAfterRecreation() {
        ActivityScenario.launch(SeatBookingFileGuideActivity::class.java).use { scenario ->
            scenario.recreate()
            scenario.onActivity { activity ->
                val view = activity.findViewById<TextView>(R.id.fileGuide)
                assertTrue(view.isTextSelectable)
                val guide = view.text.toString()
                assertEquals(activity.getString(R.string.seat_file_guide), guide)
                val example = guide.substring(guide.indexOf('{'))
                val parsed = SeatImport.parse(example.toByteArray(Charsets.UTF_8))
                assertEquals(40, parsed.totalSeats)
                assertEquals(2, parsed.bookings.size)
                assertEquals(listOf("Origin", "Town", "Terminus"), parsed.stopNames)
                assertEquals(listOf("1", "1"), parsed.bookings.map { it.seat })
                val visits = SeatImport.localVisits(SeatLocalService(
                    "example", "Example Express", "Express",
                    parsed.stopNames.map { SeatLocalStop(it) }
                ))
                val journey = SeatImport.buildJourney(
                    parsed, visits, SeatImport.autoStopMapping(parsed, visits), SeatPlans.default40()
                )
                assertEquals(listOf(0 to 1, 1 to 2),
                    journey.assignments.map { it.boardingVisit to it.alightingVisit })
                activity.findViewById<MaterialButton>(R.id.copyGuide).performClick()
                val clipboard = activity.getSystemService(ClipboardManager::class.java)
                assertEquals(guide, clipboard.primaryClip?.getItemAt(0)?.text.toString())
            }
        }
    }
}
