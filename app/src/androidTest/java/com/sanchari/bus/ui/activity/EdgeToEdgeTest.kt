package com.sanchari.bus.ui.activity

import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import com.sanchari.bus.R
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.RouteSearchResult
import com.sanchari.bus.databinding.ActivityNavigationBinding
import com.sanchari.bus.databinding.ActivityStopAlertBinding
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EdgeToEdgeTest {
    @Test
    fun allActivityPagesUseSharedInsetHandling() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val activities = checkNotNull(context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_ACTIVITIES).activities)
        assertTrue(activities.isNotEmpty())
        for (activity in activities) {
            assertTrue(activity.name, SanchariActivity::class.java.isAssignableFrom(Class.forName(activity.name)))
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 30)
    fun cutoutAndKeyboardInsetsAreAppliedOnceAcrossContentReplacement() {
        launchResults().use { scenario ->
            scenario.onActivity { activity ->
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val safe = WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 32, 0, 24))
                    .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(40, 0, 0, 0))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 220))
                    .build()
                repeat(3) {
                    assertTrue(ViewCompat.dispatchApplyWindowInsets(content, safe).isConsumed)
                    assertEquals(Rect(40, 32, 0, 220), padding(content))
                }
                val drawer = ActivityNavigationBinding.inflate(activity.layoutInflater)
                val page = ActivityStopAlertBinding.inflate(activity.layoutInflater)
                drawer.navigationContent.addView(page.root)
                activity.setContentView(drawer.root)
                ViewCompat.dispatchApplyWindowInsets(content, safe)
                assertEquals(Rect(40, 32, 0, 220), padding(content))
                assertEquals(Rect(0, 0, 0, 0), padding(page.root))
                val bars = WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 32, 0, 24)).build()
                ViewCompat.dispatchApplyWindowInsets(content, bars)
                assertEquals(Rect(0, 32, 0, 24), padding(content))
            }
        }
    }

    @Test
    fun realSystemBarsDoNotCoverResultsToolbarOrContent() {
        launchResults().use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                val decor = activity.window.decorView
                val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor))
                    .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                val toolbar = activity.findViewById<View>(R.id.toolbar)
                val location = IntArray(2)
                toolbar.getLocationInWindow(location)
                assertTrue("Toolbar overlaps the status bar", location[1] >= insets.top)
                assertTrue("Toolbar overlaps a side cutout", location[0] >= insets.left)
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                assertEquals(insets.bottom, content.paddingBottom)
                assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
            }
        }
    }

    @Test
    fun introductionToolbarReceivesExactlyOneTopInset() {
        ActivityScenario.launch(IntroductionActivity::class.java).use { scenario ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity { activity ->
                assertNotNull(activity.supportActionBar)
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val location = IntArray(2)
                activity.findViewById<View>(R.id.toolbar).getLocationInWindow(location)
                val top = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                    .getInsets(WindowInsetsCompat.Type.statusBars()).top
                assertEquals(top, content.paddingTop)
                assertEquals("Introduction toolbar must receive one status-bar inset", top, location[1])
            }
        }
    }

    @Test
    fun realKeyboardInsetsProtectContentAndClearAfterHiding() {
        launchResults().use { scenario ->
            scenario.onActivity { activity ->
                val input = EditText(activity)
                activity.setContentView(input)
                input.requestFocus()
                val keyboard = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
            awaitKeyboard(scenario, visible = true)
            scenario.onActivity { activity ->
                val content = activity.findViewById<View>(android.R.id.content)
                val insets = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                assertTrue(ime > insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
                assertEquals(ime, content.paddingBottom)
                WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    .hide(WindowInsetsCompat.Type.ime())
            }
            awaitKeyboard(scenario, visible = false)
            scenario.onActivity { activity ->
                val content = activity.findViewById<View>(android.R.id.content)
                val bars = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
                    .getInsets(WindowInsetsCompat.Type.systemBars())
                assertEquals(bars.bottom, content.paddingBottom)
            }
        }
    }

    private fun awaitKeyboard(scenario: ActivityScenario<SearchResultsActivity>, visible: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var matches = false
            scenario.onActivity { activity ->
                matches = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    ?.isVisible(WindowInsetsCompat.Type.ime()) == visible
            }
            if (matches) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                return
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Keyboard visibility did not become $visible")
    }

    private fun padding(view: View) = Rect(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom)

    private fun launchResults(): ActivityScenario<SearchResultsActivity> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, SearchResultsActivity::class.java).apply {
            putParcelableArrayListExtra(SearchResultsActivity.EXTRA_ROUTE_RESULTS, arrayListOf(
                RouteSearchResult(BusService("fixture", "Fixture", "ORDINARY", true, 0L, "08:00", "09:00"),
                    "Palai", "Kochi", 1, 2)))
            putExtra(SearchResultsActivity.EXTRA_FROM_STOP, "Palai")
            putExtra(SearchResultsActivity.EXTRA_TO_STOP, "Kochi")
        }
        return ActivityScenario.launch(intent)
    }
}
