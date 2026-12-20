package com.sanchari.bus.ui.activity

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.BusStandEventKind
import com.sanchari.bus.databinding.ActivityBusStandBinding
import com.sanchari.bus.databinding.ItemBusStandEventBinding
import com.sanchari.bus.ui.adapter.BusStandAdapter
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BusStandLayoutTest {
    @Test
    fun arrivalsAndDeparturesShowTowardsWithoutChangingTheirEventTimes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SanchariApp_NoActionBar)
            val parent = FrameLayout(context)
            val service = BusService("arrival", "Example", "Ordinary", true, 0, "--:--", "--:--")
            val route = listOf(
                BusStandSchedule.Row(1, 1, "Origin", "09:00"),
                BusStandSchedule.Row(2, 2, "Stand", "09:10"),
                BusStandSchedule.Row(3, 2, "Stand", "09:15"),
                BusStandSchedule.Row(4, 3, "Intermediate", "09:30"),
                BusStandSchedule.Row(5, 4, "Destination", "10:00")
            )
            val events = BusStandSchedule.events(service, route, 2).items +
                BusStandSchedule.events(service, route, 4).items
            assertEquals(3, events.size)
            events.forEach { event ->
                val adapter = BusStandAdapter({}, {})
                val holder = adapter.onCreateViewHolder(parent, 1)
                adapter.submitList(listOf(BusStandAdapter.Row.Event(BusStandSchedule.Upcoming(event, 5, false))))
                adapter.onBindViewHolder(holder, 0)
                val binding = ItemBusStandEventBinding.bind(holder.itemView)
                assertEquals(context.getString(R.string.bus_stand_towards, "Destination"), binding.direction.text.toString())
                assertEmphasis(binding.direction.text, listOf("Destination"),
                    ContextCompat.getColor(context, R.color.action_green))
                val rowId = if (event.kind == BusStandEventKind.ARRIVAL) event.arrivalRowId else event.departureRowId
                val time = TimetableTimeFormatter.format(requireNotNull(route.single { it.id == rowId }.time))
                assertEquals(context.getString(
                    if (event.kind == BusStandEventKind.ARRIVAL) R.string.bus_stand_scheduled_arrival
                    else R.string.bus_stand_scheduled_departure,
                    time, context.getString(R.string.bus_stand_in_minutes,
                        context.getString(R.string.bus_stand_minutes, 5))), binding.scheduledTime.text.toString())
                assertEmphasis(binding.scheduledTime.text, listOf(time, "5 min"),
                    ContextCompat.getColor(context, R.color.bus_stand_time))
                val nowAdapter = BusStandAdapter({}, {})
                nowAdapter.submitList(listOf(BusStandAdapter.Row.Event(BusStandSchedule.Upcoming(event, 0, false))))
                nowAdapter.onBindViewHolder(holder, 0)
                assertEmphasis(binding.scheduledTime.text, listOf(time),
                    ContextCompat.getColor(context, R.color.bus_stand_time))
            }
        }
    }

    @Test
    fun narrowLargeFontBoardAndEventCardsGrowWithoutClippingInBothThemes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                for (scale in listOf(1f, 2f)) {
                    val config = Configuration(instrumentation.targetContext.resources.configuration).apply {
                        fontScale = scale
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                        screenWidthDp = 320
                        screenHeightDp = 640
                    }
                    val context = ContextThemeWrapper(
                        instrumentation.targetContext.createConfigurationContext(config), R.style.Theme_SanchariApp_NoActionBar)
                    val inflater = LayoutInflater.from(context)
                    val parent = FrameLayout(context)
                    val binding = ActivityBusStandBinding.inflate(inflater, parent, false)
                    binding.clock.text = "12:59:59 PM"
                    binding.chooseStand.text = "A long bus stand location name (#12345)"
                    binding.board.layoutManager = LinearLayoutManager(context)
                    val width = (320 * context.resources.displayMetrics.density).toInt()
                    val height = (640 * context.resources.displayMetrics.density).toInt()
                    binding.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                    binding.root.layout(0, 0, width, height)
                    assertTrue("The board must retain scrolling space", binding.board.height >= height / 4)
                    assertTrue("The stand selector must stay accessible", binding.chooseStand.bottom < height)
                    assertTrue("The clock must contrast with its backdrop", ColorUtils.calculateContrast(
                        binding.clock.currentTextColor, ContextCompat.getColor(context, R.color.home_background)) >= 4.5)
                    assertTrue(binding.clock.layout.getEllipsisCount(0) == 0)
                    val hsv = FloatArray(3)
                    Color.colorToHSV(binding.clock.currentTextColor, hsv)
                    assertTrue("The digital clock must be red", hsv[0] < 15 || hsv[0] > 345)

                    val service = BusService("layout", "A long service name with its full route description",
                        "Town to Town", true, 0, "--:--", "--:--")
                    val event = BusStandSchedule.events(service, listOf(
                        BusStandSchedule.Row(1, 1, "Origin", "23:55"),
                        BusStandSchedule.Row(2, 2, "A long destination stop name", "00:30")), 1).items.single()
                    val adapter = BusStandAdapter({}, {})
                    val holder = adapter.onCreateViewHolder(parent, 1)
                    adapter.submitList(listOf(BusStandAdapter.Row.Event(BusStandSchedule.Upcoming(event, 5, true))))
                    adapter.onBindViewHolder(holder, 0)
                    holder.itemView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    holder.itemView.layout(0, 0, width, holder.itemView.measuredHeight)
                    val row = ItemBusStandEventBinding.bind(holder.itemView)
                    assertEmphasis(row.direction.text, listOf("A long destination stop name"),
                        ContextCompat.getColor(context, R.color.action_green))
                    assertEmphasis(row.scheduledTime.text, listOf("11:55 PM", "5 min"),
                        ContextCompat.getColor(context, R.color.bus_stand_time))
                    assertFalse("Only values, not the whole time label, are bold", row.scheduledTime.typeface.isBold)
                    assertEquals(if (night == Configuration.UI_MODE_NIGHT_YES) Color.WHITE else Color.BLACK,
                        ContextCompat.getColor(context, R.color.bus_stand_time))
                    assertNotNull(row.serviceIcon.drawable)
                    assertNull("Bus-type icons must retain their original colors", row.serviceIcon.imageTintList)
                    for (text in listOf(row.serviceName, row.direction, row.scheduledTime)) {
                        assertTrue(text.layout.lineCount > 0)
                        assertEquals(0, text.layout.getEllipsisCount(text.layout.lineCount - 1))
                        assertTrue(text.bottom <= holder.itemView.height)
                    }

                }
            }
        }
    }

    private fun assertEmphasis(text: CharSequence, values: List<String>, color: Int) {
        val spanned = text as Spanned
        val styles = spanned.getSpans(0, text.length, StyleSpan::class.java)
        val colors = spanned.getSpans(0, text.length, ForegroundColorSpan::class.java)
        assertEquals(values.size, styles.size)
        assertEquals(values.size, colors.size)
        for (value in values) {
            val start = text.toString().lastIndexOf(value)
            assertTrue(start >= 0)
            val style = styles.single { spanned.getSpanStart(it) == start && spanned.getSpanEnd(it) == start + value.length }
            assertEquals(Typeface.BOLD, style.style)
            val foreground = colors.single { spanned.getSpanStart(it) == start && spanned.getSpanEnd(it) == start + value.length }
            assertEquals(color, foreground.foregroundColor)
        }
    }
}
