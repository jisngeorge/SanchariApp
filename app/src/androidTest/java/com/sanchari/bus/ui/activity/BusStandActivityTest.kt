package com.sanchari.bus.ui.activity

import android.content.Context
import android.os.SystemClock
import android.view.WindowManager
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.RootMatchers.withDecorView
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.sanchari.bus.R
import com.sanchari.bus.data.local.BusStandPreferences
import com.sanchari.bus.data.local.DatabaseConstants
import com.sanchari.bus.data.local.DatabaseManager
import com.sanchari.bus.data.local.LocalVersionManager
import com.sanchari.bus.data.manager.BusStandManager
import com.sanchari.bus.data.manager.SearchManager
import com.sanchari.bus.data.model.EditorStopOption
import com.sanchari.bus.ui.adapter.BusStandAdapter
import kotlinx.coroutines.runBlocking
import org.hamcrest.Matchers.hasToString
import org.hamcrest.Matcher
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar

@RunWith(AndroidJUnit4::class)
class BusStandActivityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var savedStandPrefs: Map<String, *>
    private lateinit var savedAppPrefs: Map<String, *>

    @Before
    fun setUp() {
        savedStandPrefs = context.getSharedPreferences("BusStandPrefs", Context.MODE_PRIVATE).all.toMap()
        savedAppPrefs = context.getSharedPreferences("SanchariBusPrefs", Context.MODE_PRIVATE).all.toMap()
        context.getSharedPreferences("BusStandPrefs", Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking { DatabaseManager.initializeDatabases(context) }
        LocalVersionManager.setFirstRunCompleted(context)
        LocalVersionManager.saveLastUpdateCheckTime(context, System.currentTimeMillis())
    }

    @After
    fun restore() {
        fun restore(name: String, values: Map<String, *>) {
            val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            values.forEach { (key, value) ->
                when (value) {
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    is Float -> editor.putFloat(key, value)
                    else -> error("Unexpected preference type")
                }
            }
            editor.commit()
        }
        restore("BusStandPrefs", savedStandPrefs)
        restore("SanchariBusPrefs", savedAppPrefs)
    }

    private fun rows(activity: BusStandActivity) =
        (activity.findViewById<RecyclerView>(R.id.board).adapter as BusStandAdapter).currentList

    private fun activate(): ViewAction = object : ViewAction {
        override fun getConstraints(): Matcher<View> = isDisplayed()
        override fun getDescription() = "Activate a visible dialog action"
        override fun perform(uiController: UiController, view: View) {
            assertTrue(view.performClick())
            uiController.loopMainThreadUntilIdle()
        }
    }

    private fun await(scenario: ActivityScenario<BusStandActivity>, predicate: (BusStandActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = predicate(it) }
            if (ready) return
            SystemClock.sleep(50)
        }
        fail("Bus stand board did not reach expected state")
    }

    private fun runningStand(): EditorStopOption {
        val service = SearchManager.searchBusServicesByName(context, "").first { it.isRunning }
        val stop = SearchManager.getEditorBusStops(context, service.serviceId).first()
        return EditorStopOption(stop.stopId, stop.locationName)
    }

    @Test
    fun drawerOpensBusStandPageWithClockAndStopSelection() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.homeMenuButton)).perform(click())
            onView(withText(R.string.bus_stand_title)).perform(click())
            onView(withId(R.id.clock)).check(matches(isDisplayed()))
            onView(withId(R.id.chooseStand)).check(matches(withText(R.string.bus_stand_choose)))
            androidx.test.espresso.Espresso.pressBack()
        }
    }

    @Test
    fun freeTextIsRejectedAndOnlyAnInstalledIdCanBeSaved() {
        val option = runBlocking { BusStandManager.stops(context).first() }
        val label = context.getString(R.string.bus_stand_stop_label, option.name, option.id)
        ActivityScenario.launch(BusStandActivity::class.java).use { scenario ->
            onView(withId(R.id.chooseStand)).perform(click())
            onView(withText(R.string.bus_stand_retry)).inRoot(isDialog()).check(doesNotExist())
            onView(withId(R.id.stop)).perform(replaceText("Not an installed stop"), closeSoftKeyboard())
            onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(click())
            assertNull(BusStandPreferences(context).stand)
            onView(withText(R.string.bus_stand_select_required)).check(matches(isDisplayed()))
            onView(withId(R.id.stop)).perform(replaceText(option.name), click())
            onData(hasToString<EditorStopOption>(label)).inRoot(
                withDecorView(hasDescendant(isAssignableFrom(android.widget.AdapterView::class.java)))
            ).perform(click())
            scenario.recreate()
            await(scenario) {
                val dialog = BusStandActivity::class.java.getDeclaredField("pickerDialog")
                    .apply { isAccessible = true }.get(it) as? androidx.appcompat.app.AlertDialog
                dialog?.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.isEnabled == true
            }
            scenario.onActivity {
                assertEquals("The chosen stop ID must survive dialog recreation", option.id,
                    BusStandActivity::class.java.getDeclaredField("pickerSelectedId")
                        .apply { isAccessible = true }.get(it))
            }
            onView(withText(android.R.string.ok)).inRoot(isDialog()).perform(activate())
            assertEquals(option.id, BusStandPreferences(context).stand?.id)
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
            scenario.recreate()
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
            onView(withId(R.id.chooseStand)).check(matches(withText(label)))
        }
    }

    @Test
    fun boardUsesExactCurrentMinuteAndScreenAwakeOnlyWhileResumed() {
        val stand = runningStand()
        val preferences = BusStandPreferences(context)
        preferences.selectStand(stand)
        val event = runBlocking { BusStandManager.load(context, stand).events.first() }
        val atEvent = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, event.minute / 60)
            set(Calendar.MINUTE, event.minute % 60)
            set(Calendar.SECOND, 10)
        }.timeInMillis
        ActivityScenario.launch(BusStandActivity::class.java).use { scenario ->
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
            scenario.onActivity {
                assertEquals("now", (rows(it).first() as BusStandAdapter.Row.Text).key)
                assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                assertEquals(ContextCompat.getColor(it, R.color.bus_stand_clock),
                    it.findViewById<TextView>(R.id.clock).currentTextColor)
                it.currentTimeMillis = { atEvent }
                it.renderTime()
            }
            await(scenario) {
                rows(it).filterIsInstance<BusStandAdapter.Row.Event>().any { row ->
                    row.upcoming.event.identity == event.identity && row.upcoming.minutesAway == 0
                }
            }
            scenario.onActivity {
                it.currentTimeMillis = { atEvent + 60_000 }
                it.renderTime()
            }
            await(scenario) {
                rows(it).filterIsInstance<BusStandAdapter.Row.Event>().none { row -> row.upcoming.event.identity == event.identity }
            }
            scenario.moveToState(Lifecycle.State.STARTED)
            scenario.onActivity {
                assertEquals(0, it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            preferences.showSeconds = false
            scenario.moveToState(Lifecycle.State.RESUMED)
            await(scenario) { !it.findViewById<TextView>(R.id.clock).text.contains(Regex("\\d+:\\d+:\\d+")) }
            scenario.recreate()
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
        }
    }

    @Test
    fun changedRememberedStopShowsAnExplicitReselectionStateNotStaleServices() {
        val stand = runningStand().copy(name = "Outdated stop name")
        BusStandPreferences(context).selectStand(stand)
        ActivityScenario.launch(BusStandActivity::class.java).use { scenario ->
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row ->
                row.text == context.getString(R.string.bus_stand_changed)
            } }
            scenario.onActivity { assertTrue(rows(it).none { row -> row is BusStandAdapter.Row.Event }) }
            onView(withId(R.id.chooseStand)).perform(click())
            onView(withText(android.R.string.cancel)).inRoot(isDialog()).perform(click())
            assertEquals(stand.id, BusStandPreferences(context).stand?.id)
            assertEquals(stand.name, BusStandPreferences(context).stand?.name)
        }
    }

    @Test
    fun minuteRefreshReloadsWhenPublishedTimetableVersionChanges() {
        BusStandPreferences(context).selectStand(runningStand())
        ActivityScenario.launch(BusStandActivity::class.java).use { scenario ->
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
            val appPreferences = context.getSharedPreferences("SanchariBusPrefs", Context.MODE_PRIVATE)
            appPreferences.edit().putInt(DatabaseConstants.TIMETABLE_DB_VERSION_KEY,
                LocalVersionManager.getTimetableDbVersion(context) + 1).commit()
            scenario.onActivity { it.renderTime(System.currentTimeMillis() + 60_000) }
            await(scenario) { rows(it).filterIsInstance<BusStandAdapter.Row.Text>().any { row -> row.key == "arrivals" } }
            scenario.onActivity {
                val observed = BusStandActivity::class.java.getDeclaredField("loadedPreferenceVersion")
                    .apply { isAccessible = true }.getInt(it)
                assertEquals(LocalVersionManager.getTimetableDbVersion(context), observed)
            }
        }
    }

    @Test
    fun settingsUseBoundedButtonsAndSaveWindowsOnLeavingWithoutSaveButton() {
        val preferences = BusStandPreferences(context)
        assertEquals(5, preferences.departureWindow)
        assertEquals(5, preferences.arrivalWindow)
        assertTrue(preferences.showSeconds)
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            onView(withContentDescription(R.string.bus_stand_increase_departure)).perform(scrollTo(), click())
            onView(withId(R.id.busStandDepartureWindow)).check(matches(withText("6")))
            onView(withContentDescription(R.string.bus_stand_decrease_departure)).perform(scrollTo(), click())
            onView(withId(R.id.busStandDepartureWindow)).check(matches(withText("5")))
            scenario.onActivity {
                fun change(layoutId: Int, iconId: Int, count: Int): View {
                    val icon = it.findViewById<TextInputLayout>(layoutId).findViewById<View>(iconId)
                    repeat(count) { icon.performClick() }
                    return icon
                }
                val down = com.google.android.material.R.id.text_input_start_icon
                val up = com.google.android.material.R.id.text_input_end_icon
                assertFalse(change(R.id.busStandDepartureLayout, down, 8).isEnabled)
                assertFalse(change(R.id.busStandArrivalLayout, up, 70).isEnabled)
                for (id in listOf(R.id.busStandDepartureWindow, R.id.busStandArrivalWindow)) {
                    val field = it.findViewById<TextInputEditText>(id)
                    assertNull(field.keyListener)
                    assertFalse(field.isFocusable)
                }
                assertEquals("1", it.findViewById<TextInputEditText>(R.id.busStandDepartureWindow).text.toString())
                assertEquals("60", it.findViewById<TextInputEditText>(R.id.busStandArrivalWindow).text.toString())
            }
            // Changes are staged until the page leaves the foreground.
            assertEquals(5, preferences.departureWindow)
            assertEquals(5, preferences.arrivalWindow)
            scenario.recreate()
            assertEquals(1, preferences.departureWindow)
            assertEquals(60, preferences.arrivalWindow)
            scenario.onActivity {
                assertEquals("1", it.findViewById<TextInputEditText>(R.id.busStandDepartureWindow).text.toString())
                assertEquals("60", it.findViewById<TextInputEditText>(R.id.busStandArrivalWindow).text.toString())
                it.findViewById<TextInputLayout>(R.id.busStandDepartureLayout)
                    .findViewById<View>(com.google.android.material.R.id.text_input_end_icon).performClick()
                it.findViewById<TextInputLayout>(R.id.busStandArrivalLayout)
                    .findViewById<View>(com.google.android.material.R.id.text_input_start_icon).performClick()
            }
            onView(withId(R.id.busStandSeconds)).perform(scrollTo(), click())
            assertFalse(preferences.showSeconds)
            scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(2, preferences.departureWindow)
            assertEquals(59, preferences.arrivalWindow)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity {
                assertFalse(it.findViewById<SwitchMaterial>(R.id.busStandSeconds).isChecked)
            }
        }
    }

    @Test
    fun legacyWindowsOverSixtyAreCappedAndPersistedWithoutChangingValidValues() {
        val saved = context.getSharedPreferences("BusStandPrefs", Context.MODE_PRIVATE)
        saved.edit().putInt("departure_window", 1439).putInt("arrival_window", 61).commit()
        val preferences = BusStandPreferences(context)
        assertEquals(60, preferences.departureWindow)
        assertEquals(60, preferences.arrivalWindow)
        assertEquals(60, saved.getInt("departure_window", 0))
        assertEquals(60, saved.getInt("arrival_window", 0))
        preferences.arrivalWindow = 30
        assertEquals(30, BusStandPreferences(context).arrivalWindow)
    }

    @Test
    fun existingArrivalWindowIsPreserved() {
        BusStandPreferences(context).arrivalWindow = 30
        assertEquals(30, BusStandPreferences(context).arrivalWindow)
    }

    @Test
    fun pageRemainsUsableAndClockReadableInBothThemes() {
        val previousMode = AppCompatDelegate.getDefaultNightMode()
        try {
            for (mode in listOf(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES)) {
                instrumentation.runOnMainSync { AppCompatDelegate.setDefaultNightMode(mode) }
                ActivityScenario.launch(BusStandActivity::class.java).use { scenario ->
                    await(scenario) { it.findViewById<TextView>(R.id.clock).text.isNotBlank() }
                    onView(withId(R.id.chooseStand)).check(matches(isDisplayed()))
                    scenario.onActivity {
                        assertTrue(androidx.core.graphics.ColorUtils.calculateContrast(
                            it.findViewById<TextView>(R.id.clock).currentTextColor,
                            ContextCompat.getColor(it, R.color.home_background)) >= 4.5)
                    }
                }
            }
        } finally {
            instrumentation.runOnMainSync { AppCompatDelegate.setDefaultNightMode(previousMode) }
        }
    }
}
