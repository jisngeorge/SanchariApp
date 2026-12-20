package com.sanchari.bus.ui.activity

import android.app.permissionui.LocationButtonRequest
import android.app.permissionui.LocationButtonSession
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.core.locationbutton.LocationButton
import androidx.core.locationbutton.setLocationButtonProvider
import androidx.core.locationbutton.testing.TestLocationButtonProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onData
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.StopLocationManager
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.GeoPoint
import com.sanchari.bus.data.model.NearbyStop
import com.sanchari.bus.data.model.RouteSearchResult
import com.sanchari.bus.data.model.StopLocation
import com.sanchari.bus.databinding.ActivityMainBinding
import com.sanchari.bus.databinding.DialogStopLocationBinding
import com.sanchari.bus.ui.helper.DeviceLocationFix
import com.sanchari.bus.ui.helper.DeviceLocationSource
import com.sanchari.bus.ui.helper.StopLocationHandler
import org.hamcrest.Matchers.anything
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 37)
class SystemLocationButtonTest {
    private lateinit var binding: ActivityMainBinding
    private lateinit var popup: DialogStopLocationBinding
    private lateinit var handler: StopLocationHandler
    private var fixCount = 0
    private var queryCount = 0

    @Test
    fun requiresAnExplicitGrantEvenWithExistingPermissionAndDiscardsFixOnPause() {
        launch().use { scenario ->
            val provider = openPopup(scenario)
            await(scenario) { provider.session != null }
            scenario.onActivity {
                assertEquals(0, fixCount)
                assertEquals(0, queryCount)
                assertFalse(popup.findNearbyStops.isShown)
                provider.respond(true)
            }
            await(scenario) { popup.nearbyStops.adapter?.count == 2 }
            scenario.onActivity {
                popup.radiusInput.setText("0.15")
                popup.findNearbyStops.performClick()
            }
            await(scenario) { popup.nearbyStops.adapter?.count == 1 && popup.nearbyStops.isShown }
            scenario.onActivity {
                assertEquals(1, fixCount)
                handler.onPause()
                handler.onResume()
                assertFalse(popup.nearbyStops.isShown)
                assertFalse(popup.findNearbyStops.isShown)
                assertEquals(1, fixCount)
            }
        }
    }

    @Test
    fun denialShowsAnErrorWithoutLookup() {
        launch().use { scenario ->
            val provider = openPopup(scenario)
            await(scenario) { provider.session != null }
            scenario.onActivity { provider.respond(false) }
            await(scenario) { popup.locationStatus.text.contains("Allow location access") }
            scenario.onActivity { assertEquals(0, queryCount) }
        }
    }

    @Test
    fun closingPopupIgnoresDelayedPermissionResult() {
        launch().use { scenario ->
            val provider = openPopup(scenario)
            await(scenario) { provider.session != null }
            scenario.onActivity {
                handler.close()
                provider.respond(true)
                assertEquals(0, fixCount)
                assertEquals("", binding.fromAutocomplete.text.toString())
            }
        }
    }

    private class ButtonProvider(context: Context) : TestLocationButtonProvider(context) {
        var session: LocationButtonSession? = null
        override fun onSessionRequestReceived(request: LocationButtonRequest, session: LocationButtonSession) {
            this.session = session
        }
        fun respond(granted: Boolean) = notifyPermissionResult(checkNotNull(session), granted)
    }

    private fun openPopup(scenario: ActivityScenario<SearchResultsActivity>): ButtonProvider {
        scenario.onActivity { binding.stopLocationButton.performClick() }
        onData(anything()).inRoot(isDialog()).atPosition(0).perform(click())
        onView(withId(R.id.findNearbyStops)).inRoot(isDialog()).check { button, error ->
            if (error != null) throw error
            var parent = button.parent as View
            while (parent !is androidx.core.widget.NestedScrollView) parent = parent.parent as View
            popup = DialogStopLocationBinding.bind(parent)
        }
        val provider = ButtonProvider(InstrumentationRegistry.getInstrumentation().targetContext)
        scenario.onActivity {
            val container = popup.currentLocationButtonContainer
            val button = container.getChildAt(0) as LocationButton
            container.removeView(button)
            button.setLocationButtonProvider(provider)
            container.addView(button)
        }
        return provider
    }

    private fun launch(): ActivityScenario<SearchResultsActivity> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, SearchResultsActivity::class.java).apply {
            putParcelableArrayListExtra(SearchResultsActivity.EXTRA_ROUTE_RESULTS, arrayListOf(
                RouteSearchResult(BusService("fixture", "Fixture", "ORDINARY", true, 0L, "08:00", "09:00"),
                    "Palai", "Kochi", 1, 2)))
            putExtra(SearchResultsActivity.EXTRA_FROM_STOP, "Palai")
            putExtra(SearchResultsActivity.EXTRA_TO_STOP, "Kochi")
        }
        return ActivityScenario.launch<SearchResultsActivity>(intent).also { scenario ->
            scenario.onActivity { activity ->
                binding = ActivityMainBinding.inflate(activity.layoutInflater)
                activity.setContentView(binding.root)
                handler = StopLocationHandler(activity, binding, { null }, { true },
                    deviceLocation = DeviceLocationSource {
                        fixCount++
                        DeviceLocationFix(GeoPoint(10.0, 76.0), false, 10f)
                    },
                    nearbyLookup = { _, radius ->
                        queryCount++
                        StopLocationManager.rankNearby(listOf(
                            NearbyStop(StopLocation(1, "Palai", GeoPoint(10.0, 76.0)), 100.0),
                            NearbyStop(StopLocation(2, "Kochi", GeoPoint(10.1, 76.1)), 200.0)), radius)
                    },
                    permissionGranted = { true },
                    permissionRegistry = activity.activityResultRegistry)
                handler.setup(null)
                activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onPause(owner: LifecycleOwner) = handler.onPause()
                    override fun onStop(owner: LifecycleOwner) = handler.onStop(activity.isChangingConfigurations)
                    override fun onDestroy(owner: LifecycleOwner) = handler.destroy()
                })
            }
        }
    }

    private fun await(scenario: ActivityScenario<SearchResultsActivity>, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var ready = false
            scenario.onActivity { ready = condition() }
            if (ready) return
            SystemClock.sleep(25)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("System location button did not reach the expected state")
    }
}
