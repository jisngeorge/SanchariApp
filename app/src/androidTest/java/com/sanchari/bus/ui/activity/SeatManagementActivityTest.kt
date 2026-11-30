package com.sanchari.bus.ui.activity

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.appbar.MaterialToolbar
import com.sanchari.bus.R
import com.sanchari.bus.data.local.DatabaseConstants
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.data.manager.SeatImportPreview
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatVisit
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.hamcrest.Matchers.equalTo
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatManagementActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val createdJourneys = mutableListOf<String>()
    private val files = mutableListOf<File>()
    private var monitor: Instrumentation.ActivityMonitor? = null

    @After
    fun tearDown() {
        monitor?.let(instrumentation::removeMonitor)
        SeatJourneyStore(context).use { store -> createdJourneys.forEach { store.delete(it) } }
        files.forEach { it.delete() }
    }

    @Test
    fun importLinksTimetableServiceFromPickerAndOpensSeatGrid() {
        runBlocking { DatabaseManager.initializeDatabases(context) }
        val route = firstUsableRoute()
        val reference = "fixture-${UUID.randomUUID()}"
        val json = """{"date":"2026-01-01","serviceName":${JSONObject.quote(route.name)},
            "busType":${JSONObject.quote(route.type)},"departureTime":"${route.time}","totalSeats":40,
            "bookings":[{"bookingReference":"$reference","seat":"1",
            "boardingStop":${JSONObject.quote(route.from.uppercase())},"alightingStop":${JSONObject.quote(route.to)}}]}"""
        interceptPicker(json)
        ActivityScenario.launch(SeatManagementActivity::class.java).use {
            onView(withId(R.id.importJourney)).perform(click())
            waitFor("import content") {
                activity<SeatImportActivity>()?.findViewById<View>(R.id.importContent)?.visibility == View.VISIBLE
            }
            assertTrue(text<SeatImportActivity>(R.id.fileSummary).contains("Bookings: 1"))
            assertEquals("40", text<SeatImportActivity>(R.id.totalSeats))
            assertTrue(text<SeatImportActivity>(R.id.planName).contains("40"))
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.linkService).performClick() }
            waitFor("service results") { activity<SeatServicePickerActivity>()?.childCount(R.id.serviceResults)?.let { it > 0 } == true }
            onMain { activity<SeatServicePickerActivity>()!!.findViewById<ViewGroup>(R.id.serviceResults).getChildAt(0).performClick() }
            waitFor("linked route") { text<SeatImportActivity>(R.id.routeSummary).contains(route.name) }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.createJourney).performClick() }
            waitFor("journey dashboard") { activity<SeatJourneyActivity>() != null }
            waitFor("seat summary") { text<SeatJourneyActivity>(R.id.freeSummary).contains("of 40") }
        }
        SeatJourneyStore(context).use { store ->
            val stored = store.list().single { it.journey.assignments.any { a -> a.id == reference } }
            createdJourneys += stored.id
            assertEquals(route.name, stored.serviceName)
            assertFalse(stored.temporary)
            assertEquals(40, stored.journey.seats.size)
        }
    }

    @Test
    fun unmatchedFileUsesSavedLocalServiceThatStaysOutOfTimetable() {
        runBlocking { DatabaseManager.initializeDatabases(context) }
        val tag = UUID.randomUUID().toString().take(8)
        val name = "Seat local $tag"
        val json = """{"date":"2026-01-01","serviceName":"$name","stops":[
            {"name":"Origin $tag","time":"07:00"},{"name":"Middle $tag"},{"name":"End $tag"}],
            "bookings":[{"bookingReference":"R-$tag","seat":"1",
            "boardingStop":"Middle $tag","alightingStop":"End $tag","passengerName":"Example"}]}"""
        interceptPicker(json)
        ActivityScenario.launch(SeatManagementActivity::class.java).use {
            onView(withId(R.id.importJourney)).perform(click())
            waitFor("import content") {
                activity<SeatImportActivity>()?.findViewById<View>(R.id.importContent)?.visibility == View.VISIBLE
            }
            assertTrue(onMain { activity<SeatImportActivity>()!!.findViewById<TextInputLayout>(R.id.totalSeatsLayout).error != null })
            onView(withId(R.id.totalSeats)).perform(replaceText("4"), closeSoftKeyboard())
            waitFor("plan for 4") { text<SeatImportActivity>(R.id.planName).contains("4") }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.useLocalService).performClick() }
            waitFor("local services") { activity<SeatLocalServicesActivity>() != null }
            onMain { activity<SeatLocalServicesActivity>()!!.findViewById<View>(R.id.libraryNew).performClick() }
            waitFor("prefilled stops") { activity<SeatLocalServiceActivity>()?.childCount(R.id.serviceStops) == 3 }
            assertEquals(name, text<SeatLocalServiceActivity>(R.id.serviceName))
            onMain { activity<SeatLocalServiceActivity>()!!.findViewById<View>(R.id.saveService).performClick() }
            waitFor("local route") { text<SeatImportActivity>(R.id.routeSummary).contains(name) }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.createJourney).performClick() }
            waitFor("local dashboard") {
                activity<SeatJourneyActivity>()?.findViewById<View>(R.id.temporaryBanner)?.visibility == View.VISIBLE
            }
            waitFor("summary") { text<SeatJourneyActivity>(R.id.freeSummary).contains("of 4") }
        }
        SeatJourneyStore(context).use { store ->
            val stored = store.list().single { it.serviceName == name }
            createdJourneys += stored.id
            assertTrue(stored.temporary)
            assertEquals(listOf("Origin $tag", "Middle $tag", "End $tag"), stored.journey.visits.map { it.name })
            assertEquals(4, stored.journey.seats.size)
            store.listLocalServices().filter { it.name == name }.forEach { store.deleteLocalService(it.id) }
        }
        assertTrue(SearchManager.searchBusServicesByName(context, name).isEmpty())
    }

    @Test
    fun manualEntryRequiresTotalSeatAndBothDifferentStops() {
        ActivityScenario.launch(SeatManualEntryActivity::class.java).use {
            onView(withId(R.id.continueManual)).perform(click())
            onMain {
                val page = activity<SeatManualEntryActivity>()!!
                assertNotNull(page.findViewById<TextInputLayout>(R.id.totalSeatsLayout).error)
                val row = page.findViewById<ViewGroup>(R.id.manualBookings).getChildAt(0)
                listOf(R.id.seatNumberLayout, R.id.boardingStopLayout, R.id.alightingStopLayout).forEach { id ->
                    assertNotNull(row.findViewById<TextInputLayout>(id).error)
                }
                page.findViewById<TextView>(R.id.totalSeats).text = "0"
                row.findViewById<TextView>(R.id.seatNumber).text = "1"
                row.findViewById<TextView>(R.id.boardingStop).text = " Origin "
                row.findViewById<TextView>(R.id.alightingStop).text = "origin"
            }
            onView(withId(R.id.continueManual)).perform(click())
            onMain {
                val page = activity<SeatManualEntryActivity>()!!
                assertNotNull(page.findViewById<TextInputLayout>(R.id.totalSeatsLayout).error)
                assertNotNull(page.findViewById<TextInputLayout>(R.id.alightingStopLayout).error)
                page.findViewById<TextView>(R.id.totalSeats).text = "201"
            }
            onView(withId(R.id.continueManual)).perform(click())
            assertNotNull(onMain { activity<SeatManualEntryActivity>()!!.findViewById<TextInputLayout>(R.id.totalSeatsLayout).error })
            assertNull(activity<SeatImportActivity>())
        }
    }

    @Test
    fun manualStopSearchHasIndependentDropdownsAndAllowsNewNames() {
        runBlocking { DatabaseManager.initializeDatabases(context) }
        val route = firstUsableRoute()
        ActivityScenario.launch(SeatManualEntryActivity::class.java).use {
            waitFor("stop suggestions") {
                text<SeatManualEntryActivity>(R.id.manualServiceSummary) == context.getString(R.string.seat_manual_stop_search) &&
                    onMain { manualStop(R.id.boardingStop).adapter.count > 0 }
            }
            assertFalse(onMain { manualStop(R.id.boardingStop).enoughToFilter() })
            onView(withId(R.id.boardingStop)).perform(scrollTo(), click(), replaceText(route.from))
            waitFor("boarding matches") {
                onMain { manualStop(R.id.boardingStop).let { f -> f.isPopupShowing && suggestions(f).contains(route.from) } }
            }
            onData(equalTo(route.from)).inRoot(isPlatformPopup()).perform(click())
            assertEquals(route.from, text<SeatManualEntryActivity>(R.id.boardingStop))
            onView(withId(R.id.alightingStop)).perform(scrollTo(), click(), replaceText(route.to))
            waitFor("alighting matches") {
                onMain { manualStop(R.id.alightingStop).let { f -> f.isPopupShowing && suggestions(f).contains(route.to) } }
            }
            onData(equalTo(route.to)).inRoot(isPlatformPopup()).perform(click())
            assertEquals(route.from, text<SeatManualEntryActivity>(R.id.boardingStop))
            assertEquals(route.to, text<SeatManualEntryActivity>(R.id.alightingStop))
            onMain {
                val page = activity<SeatManualEntryActivity>()!!
                page.findViewById<TextView>(R.id.totalSeats).text = "40"
                page.findViewById<TextView>(R.id.seatNumber).text = "1"
            }
            onView(withId(R.id.boardingStop)).perform(scrollTo(), click(), replaceText("New boarding place"))
            onView(withId(R.id.alightingStop)).perform(scrollTo(), click(), replaceText("New alighting place"), closeSoftKeyboard())
            onView(withId(R.id.continueManual)).perform(click())
            waitFor("setup with new names") { text<SeatImportActivity>(R.id.fileSummary).contains("Manually entered") }
            onMain { activity<SeatImportActivity>()!!.onBackPressedDispatcher.onBackPressed() }
            waitFor("manual entry again") { activity<SeatManualEntryActivity>() != null }
        }
    }

    @Test
    fun earlyServiceLinkScopesStopSearchAndCarriesThroughSetup() {
        runBlocking { DatabaseManager.initializeDatabases(context) }
        val route = firstUsableRoute()
        ActivityScenario.launch(SeatManualEntryActivity::class.java).use { scenario ->
            onView(withId(R.id.linkManualService)).perform(click())
            waitFor("service picker") { activity<SeatServicePickerActivity>()?.childCount(R.id.serviceResults)?.let { it > 0 } == true }
            onView(withId(R.id.serviceSearch)).perform(replaceText(route.name), closeSoftKeyboard())
            waitFor("requested service") {
                onMain {
                    val results = activity<SeatServicePickerActivity>()?.findViewById<ViewGroup>(R.id.serviceResults)
                        ?: return@onMain false
                    (0 until results.childCount).any {
                        results.getChildAt(it).findViewById<TextView>(R.id.matchName).text.toString() == route.name
                    }
                }
            }
            onMain {
                val results = activity<SeatServicePickerActivity>()!!.findViewById<ViewGroup>(R.id.serviceResults)
                (0 until results.childCount).map(results::getChildAt).first {
                    it.findViewById<TextView>(R.id.matchName).text.toString() == route.name
                }.performClick()
            }
            waitFor("linked service") { text<SeatManualEntryActivity>(R.id.manualServiceSummary).contains(route.name) }
            val linked = runBlocking {
                requireNotNull(SeatJourneyImporter.timetableService(context, route.serviceId))
            }
            val expected = linked.visits.map { it.name }.distinctBy { it.lowercase() }
            onMain {
                assertEquals(expected, suggestions(manualStop(R.id.boardingStop)))
                assertEquals(expected, suggestions(manualStop(R.id.alightingStop)))
                val page = activity<SeatManualEntryActivity>()!!
                page.findViewById<TextView>(R.id.totalSeats).text = "40"
                page.findViewById<TextView>(R.id.seatNumber).text = "3"
            }
            onView(withId(R.id.boardingStop)).perform(scrollTo(), click(), replaceText(route.from))
            waitFor("linked boarding matches") {
                onMain { manualStop(R.id.boardingStop).isPopupShowing && suggestions(manualStop(R.id.boardingStop)).contains(route.from) }
            }
            onData(equalTo(route.from)).inRoot(isPlatformPopup()).perform(click())
            onView(withId(R.id.boardingStop)).perform(closeSoftKeyboard())
            onView(withId(R.id.alightingStop)).perform(scrollTo())
            onMain {
                manualStop(R.id.alightingStop).requestFocus()
                manualStop(R.id.alightingStop).setText(route.to)
            }
            waitFor("linked alighting matches") {
                onMain { manualStop(R.id.alightingStop).isPopupShowing && suggestions(manualStop(R.id.alightingStop)).contains(route.to) }
            }
            onData(equalTo(route.to)).inRoot(isPlatformPopup()).perform(click())
            onView(withId(R.id.continueManual)).perform(closeSoftKeyboard())
            scenario.recreate()
            waitFor("restored service") { text<SeatManualEntryActivity>(R.id.manualServiceSummary).contains(route.name) }
            assertEquals(route.from, text<SeatManualEntryActivity>(R.id.boardingStop))
            assertEquals(route.to, text<SeatManualEntryActivity>(R.id.alightingStop))
            onView(withId(R.id.continueManual)).perform(click())
            waitFor("prelinked setup") { text<SeatImportActivity>(R.id.routeSummary).contains(route.name) }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.createJourney).performClick() }
            waitFor("prelinked dashboard") { text<SeatJourneyActivity>(R.id.freeSummary).contains("of 40") }
            val id = onMain { activity<SeatJourneyActivity>()!!.intent.getStringExtra(SeatBaseActivity.EXTRA_JOURNEY_ID)!! }
            createdJourneys += id
            assertEquals(route.serviceId, stored(id)!!.serviceId)
            assertEquals("3", stored(id)!!.journey.assignments.single().seat)
            onMain { activity<SeatJourneyActivity>()!!.onBackPressedDispatcher.onBackPressed() }
            waitFor("manual entry finished after creation") { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }
        }
    }

    @Test
    fun unlinkingServiceKeepsEnteredStops() {
        runBlocking { DatabaseManager.initializeDatabases(context) }
        ActivityScenario.launch(SeatManualEntryActivity::class.java).use {
            onView(withId(R.id.linkManualService)).perform(click())
            waitFor("service picker") { activity<SeatServicePickerActivity>()?.childCount(R.id.serviceResults)?.let { it > 0 } == true }
            onMain { activity<SeatServicePickerActivity>()!!.findViewById<ViewGroup>(R.id.serviceResults).getChildAt(0).performClick() }
            waitFor("linked service") { text<SeatManualEntryActivity>(R.id.manualServiceSummary).contains("Timetable service:") }
            onMain {
                manualStop(R.id.boardingStop).setText("Custom boarding", false)
                manualStop(R.id.alightingStop).setText("Custom alighting", false)
            }
            onView(withId(R.id.unlinkManualService)).perform(scrollTo(), click())
            waitFor("all stops restored") { text<SeatManualEntryActivity>(R.id.manualServiceSummary) == context.getString(R.string.seat_manual_stop_search) }
            assertEquals("Custom boarding", text<SeatManualEntryActivity>(R.id.boardingStop))
            assertEquals("Custom alighting", text<SeatManualEntryActivity>(R.id.alightingStop))
            assertEquals(View.GONE, onMain { activity<SeatManualEntryActivity>()!!.findViewById<View>(R.id.unlinkManualService).visibility })
        }
    }

    private fun manualStop(id: Int) = activity<SeatManualEntryActivity>()!!.findViewById<MaterialAutoCompleteTextView>(id)

    private fun suggestions(field: MaterialAutoCompleteTextView) =
        (0 until field.adapter.count).map { field.adapter.getItem(it).toString() }

    @Test
    fun manualEntryPreservesRowsAndCreatesJourneyWithoutAFile() {
        val tag = UUID.randomUUID().toString().take(8)
        val origin = "Origin $tag"
        val end = "End $tag"
        val localName = "$origin – $end"
        ActivityScenario.launch(SeatManagementActivity::class.java).use {
            onView(withId(R.id.manualJourney)).perform(click())
            waitFor("manual entry") { activity<SeatManualEntryActivity>() != null }
            val originalPage = onMain {
                val page = activity<SeatManualEntryActivity>()!!
                page.findViewById<TextView>(R.id.totalSeats).text = "40"
                val row = page.findViewById<ViewGroup>(R.id.manualBookings).getChildAt(0)
                row.findViewById<TextView>(R.id.seatNumber).text = "1"
                row.findViewById<TextView>(R.id.boardingStop).text = origin
                row.findViewById<TextView>(R.id.alightingStop).text = end
                row.findViewById<TextView>(R.id.passengerName).text = "Discarded example"
                row.findViewById<TextView>(R.id.passengerPhone).text = "0000000001"
                page.findViewById<View>(R.id.addManualBooking).performClick()
                val second = page.findViewById<ViewGroup>(R.id.manualBookings).getChildAt(1)
                assertEquals(origin, second.findViewById<TextView>(R.id.boardingStop).text.toString())
                assertEquals("", second.findViewById<TextView>(R.id.passengerName).text.toString())
                assertEquals("", second.findViewById<TextView>(R.id.passengerPhone).text.toString())
                second.findViewById<TextView>(R.id.seatNumber).text = "2"
                second.findViewById<TextView>(R.id.passengerName).text = " Example Passenger "
                second.findViewById<TextView>(R.id.passengerPhone).text = " +00 0000000000 "
                row.findViewById<View>(R.id.removeBooking).performClick()
                page.recreate()
                page
            }
            waitFor("restored manual row") {
                originalPage.isDestroyed &&
                    activity<SeatManualEntryActivity>()?.findViewById<TextView>(R.id.seatNumber)?.text?.toString() == "2"
            }
            assertEquals("40", text<SeatManualEntryActivity>(R.id.totalSeats))
            assertEquals(origin, text<SeatManualEntryActivity>(R.id.boardingStop))
            assertEquals(end, text<SeatManualEntryActivity>(R.id.alightingStop))
            assertEquals("Example Passenger", text<SeatManualEntryActivity>(R.id.passengerName))
            assertEquals("+00 0000000000", text<SeatManualEntryActivity>(R.id.passengerPhone))
            onView(withId(R.id.continueManual)).perform(closeSoftKeyboard(), click())
            waitFor("manual setup") { text<SeatImportActivity>(R.id.fileSummary).contains("Manually entered") }
            assertEquals("40", text<SeatImportActivity>(R.id.totalSeats))
            assertEquals(View.GONE, onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.chooseAnotherFile).visibility })
            onMain { activity<SeatImportActivity>()!!.onBackPressedDispatcher.onBackPressed() }
            waitFor("back to entries") { activity<SeatManualEntryActivity>() != null }
            assertEquals("2", text<SeatManualEntryActivity>(R.id.seatNumber))
            assertEquals("Example Passenger", text<SeatManualEntryActivity>(R.id.passengerName))
            assertEquals("+00 0000000000", text<SeatManualEntryActivity>(R.id.passengerPhone))
            onView(withId(R.id.continueManual)).perform(click())
            waitFor("setup again") { text<SeatImportActivity>(R.id.fileSummary).contains("Manually entered") }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.useLocalService).performClick() }
            waitFor("local services") { activity<SeatLocalServicesActivity>() != null }
            onMain { activity<SeatLocalServicesActivity>()!!.findViewById<View>(R.id.libraryNew).performClick() }
            waitFor("local stop editor") { activity<SeatLocalServiceActivity>()?.childCount(R.id.serviceStops) == 2 }
            onMain { activity<SeatLocalServiceActivity>()!!.findViewById<View>(R.id.saveService).performClick() }
            waitFor("local route") { text<SeatImportActivity>(R.id.routeSummary).contains(origin) }
            onMain { activity<SeatImportActivity>()!!.findViewById<View>(R.id.createJourney).performClick() }
            waitFor("manual journey") { text<SeatJourneyActivity>(R.id.freeSummary).contains("of 40") }
            val saved = SeatJourneyStore(context).use { store -> store.list().single { it.serviceName == localName } }
            createdJourneys += saved.id
            assertEquals(listOf("2"), saved.journey.assignments.map { a -> a.seat })
            assertEquals(0 to 1, saved.journey.assignments.single().let { a -> a.boardingVisit to a.alightingVisit })
            assertEquals("Example Passenger", saved.journey.assignments.single().passengerName)
            assertEquals("+00 0000000000", saved.journey.assignments.single().passengerPhone)
            onMain { activity<SeatJourneyActivity>()!!.onBackPressedDispatcher.onBackPressed() }
            waitFor("home after journey") { activity<SeatManagementActivity>() != null }
            assertNull(activity<SeatManualEntryActivity>())
        }
        SeatJourneyStore(context).use { store ->
            store.listLocalServices().filter { it.name == localName }.forEach { store.deleteLocalService(it.id) }
        }
    }

    @Test
    fun conductorHandlesDueBoardingAlightingWalkOnAndCompletion() {
        val id = createJourney(
            SeatAssignment("B1", "1", 1, 2, SeatAssignmentKind.BOOKING, SeatAssignmentStatus.PENDING, passengerName = "Asha")
        )
        ActivityScenario.launch<SeatJourneyActivity>(journeyIntent(id)).use { scenario ->
            waitFor("summary") { text<SeatJourneyActivity>(R.id.freeSummary).contains("1 of 2") }
            assertEquals(0, onMain {
                activity<SeatJourneyActivity>()!!.findViewById<MaterialToolbar>(R.id.toolbar).menu.size()
            })
            onMain { activity<SeatJourneyActivity>()!!.findViewById<View>(R.id.nextStop).performClick() }
            waitFor("boarding due") { dueText().contains("boards here") }
            onMain { firstDueAction().performClick() }
            waitFor("boarded") { assignment(id, "B1")?.status == SeatAssignmentStatus.BOARDED }
            onMain { activity<SeatJourneyActivity>()!!.findViewById<View>(R.id.nextStop).performClick() }
            waitFor("alighting due") { dueText().contains("gets off here") }
            onMain { firstDueAction().performClick() }
            waitFor("alighted") { assignment(id, "B1")?.actualAlightingVisit == 2 }

            onMain { seatBox("2").performClick() }
            waitFor("details") { activity<SeatDetailsActivity>()?.findViewById<View>(R.id.walkOnSection)?.visibility == View.VISIBLE }
            onMain { activity<SeatDetailsActivity>()!!.findViewById<View>(R.id.allocate).performClick() }
            waitFor("walk-on") { stored(id)?.journey?.assignments?.any { it.kind == SeatAssignmentKind.WALK_ON } == true }
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            instrumentation.runOnMainSync { activity<SeatDetailsActivity>()!!.onBackPressedDispatcher.onBackPressed() }
            waitFor("dashboard again") { activity<SeatJourneyActivity>() != null }
            waitFor("seat 2 occupied") {
                onMain { seatBox("2").findViewById<TextView>(R.id.seatStatus).text.toString() } == "Occupied"
            }

            onMain { activity<SeatJourneyActivity>()!!.findViewById<View>(R.id.nextStop).performClick() }
            waitFor("walk-on gets off") { dueText().contains("gets off here") }
            onMain { firstDueAction().performClick() }
            waitFor("walk-on alighted") {
                stored(id)?.journey?.assignments?.single { it.kind == SeatAssignmentKind.WALK_ON }?.status ==
                    SeatAssignmentStatus.ALIGHTED
            }
            onView(withId(R.id.action_complete)).perform(scrollTo(), click())
            onView(withText(R.string.seat_confirm)).inRoot(isDialog()).perform(click())
            waitFor("complete") { stored(id)?.journey?.complete == true }
            scenario.recreate()
            waitFor("banner after recreation") {
                activity<SeatJourneyActivity>()?.findViewById<View>(R.id.completeBanner)?.visibility == View.VISIBLE
            }
            onView(withId(R.id.action_reopen)).perform(scrollTo(), click())
            onView(withText(R.string.seat_confirm)).inRoot(isDialog()).perform(click())
            waitFor("reopened") { stored(id)?.journey?.complete == false }
            onView(withId(R.id.action_delete)).perform(scrollTo(), click())
            onView(withText(R.string.seat_confirm)).inRoot(isDialog()).perform(click())
            waitFor("deleted") { stored(id) == null }
        }
    }

    @Test
    fun noShowIsConfirmedFromDueList() {
        val id = createJourney(
            SeatAssignment("B1", "1", 1, 3, SeatAssignmentKind.BOOKING, SeatAssignmentStatus.PENDING)
        )
        SeatJourneyStore(context).use { it.update(id) { j -> j.copy(currentVisit = 2) } }
        ActivityScenario.launch<SeatJourneyActivity>(journeyIntent(id)).use {
            waitFor("overdue") { dueText().contains("not boarded") }
            onMain { firstDueAction().performClick() }
            onView(withText(R.string.seat_confirm)).inRoot(isDialog()).perform(click())
            waitFor("no-show") { assignment(id, "B1")?.status == SeatAssignmentStatus.NO_SHOW }
            waitFor("seat free") { text<SeatJourneyActivity>(R.id.freeSummary).contains("2 of 2") }
        }
    }

    @Test
    fun bookingPageAddsAndEditsPendingBookings() {
        val id = createJourney()
        val intent = Intent(context, SeatBookingActivity::class.java)
            .putExtra(SeatBaseActivity.EXTRA_JOURNEY_ID, id).putExtra(SeatBaseActivity.EXTRA_SEAT, "2")
        ActivityScenario.launch<SeatBookingActivity>(intent).use {
            waitFor("form") { activity<SeatBookingActivity>()?.findViewById<View>(R.id.saveBooking)?.isEnabled == true }
            assertTrue(text<SeatBookingActivity>(R.id.availabilityHelp).contains("Seat 2 is free"))
            onView(withId(R.id.reference)).perform(replaceText("NEW-1"), closeSoftKeyboard())
            onView(withId(R.id.passengerPhone)).perform(replaceText("0000000000"), closeSoftKeyboard())
            onView(withId(R.id.saveBooking)).perform(click())
            waitFor("saved") { assignment(id, "NEW-1") != null }
        }
        val saved = requireNotNull(assignment(id, "NEW-1"))
        assertEquals("2", saved.seat)
        assertEquals(0 to 3, saved.boardingVisit to saved.alightingVisit)
        assertEquals("0000000000", saved.passengerPhone)
        val edit = Intent(context, SeatBookingActivity::class.java)
            .putExtra(SeatBaseActivity.EXTRA_JOURNEY_ID, id).putExtra(SeatBaseActivity.EXTRA_ASSIGNMENT_ID, "NEW-1")
        ActivityScenario.launch<SeatBookingActivity>(edit).use {
            waitFor("edit form") { text<SeatBookingActivity>(R.id.reference) == "NEW-1" }
            assertFalse(onMain { activity<SeatBookingActivity>()!!.findViewById<View>(R.id.reference).isEnabled })
            onView(withId(R.id.passengerName)).perform(replaceText("Ravi"), closeSoftKeyboard())
            onView(withId(R.id.saveBooking)).perform(click())
            waitFor("edited") { assignment(id, "NEW-1")?.passengerName == "Ravi" }
        }
    }

    private data class Route(val name: String, val type: String, val from: String, val to: String, val time: String, val serviceId: String)

    private fun firstUsableRoute(): Route = SQLiteDatabase.openDatabase(
        context.getDatabasePath(DatabaseConstants.TIMETABLE_DATABASE_NAME).absolutePath, null, SQLiteDatabase.OPEN_READONLY
    ).use { db ->
        db.rawQuery(
            """SELECT b.serviceId, b.name, COALESCE(b.type, ''), s.locationName, r.scheduledTime
               FROM BusService b JOIN RouteStop r ON r.serviceId = b.serviceId JOIN Stop s ON s.stopId = r.stopId
               ORDER BY b.serviceId, r.stopOrder""", null
        ).use { cursor ->
            var service: String? = null
            var start: Route? = null
            while (cursor.moveToNext()) {
                if (cursor.getString(0) != service) {
                    service = cursor.getString(0)
                    val time = cursor.getString(4).orEmpty()
                    start = if (Regex("""\d\d:\d\d""").matches(time)) {
                        Route(cursor.getString(1), cursor.getString(2), cursor.getString(3), "", time, cursor.getString(0))
                    } else null
                } else if (start != null && !cursor.getString(3).equals(start.from, ignoreCase = true)) {
                    return start.copy(to = cursor.getString(3))
                }
            }
            error("No usable timetable route")
        }
    }

    private fun interceptPicker(json: String) {
        val file = File(context.cacheDir, "seat-${UUID.randomUUID()}.json").apply { writeText(json) }
        files += file
        monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
                    Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
                } else null
        }.also(instrumentation::addMonitor)
    }

    private fun createJourney(vararg assignments: SeatAssignment): String {
        val visits = listOf("Origin", "Board", "Alight", "End").mapIndexed { index, name ->
            val time = "08:${index}0"
            SeatVisit(listOf(index + 1), -(index + 1), name, emptyList(), time, time)
        }
        val journey = SeatJourney(visits, listOf("1", "2"), assignments.toList(), 0)
        return SeatJourneyStore(context).use {
            it.create(SeatImportPreview("LOCAL-test", "2026-01-01", 0, journey, "Seat UI test", "", true)).id
        }.also { createdJourneys += it }
    }

    private fun journeyIntent(id: String) =
        Intent(context, SeatJourneyActivity::class.java).putExtra(SeatBaseActivity.EXTRA_JOURNEY_ID, id)

    private fun stored(id: String) = SeatJourneyStore(context).use { it.get(id) }

    private fun assignment(id: String, assignmentId: String) =
        stored(id)?.journey?.assignments?.singleOrNull { it.id == assignmentId }

    private fun <T> onMain(block: () -> T): T {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private inline fun <reified T : Activity> activity(): T? = onMain {
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<T>().firstOrNull()
    }

    private inline fun <reified T : Activity> text(id: Int): String =
        onMain { activity<T>()?.findViewById<TextView>(id)?.text?.toString().orEmpty() }

    private fun Activity.childCount(id: Int) = findViewById<ViewGroup>(id).childCount

    private fun dueText(): String = onMain {
        val list = activity<SeatJourneyActivity>()?.findViewById<ViewGroup>(R.id.dueList) ?: return@onMain ""
        (0 until list.childCount).joinToString("\n") {
            list.getChildAt(it).findViewById<TextView>(R.id.dueTitle).text.toString()
        }
    }

    private fun firstDueAction(): View =
        activity<SeatJourneyActivity>()!!.findViewById<ViewGroup>(R.id.dueList).getChildAt(0).findViewById(R.id.dueAction)

    private fun seatBox(seat: String): View {
        val grid = activity<SeatJourneyActivity>()!!.findViewById<ViewGroup>(R.id.seatGrid)
        return (0 until grid.childCount).map(grid::getChildAt)
            .first { it.contentDescription?.startsWith("Seat $seat.") == true }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            val met = try {
                condition()
            } catch (e: RuntimeException) {
                false
            }
            if (met) return
            SystemClock.sleep(50)
        }
        fail("Timed out waiting for $what")
    }
}