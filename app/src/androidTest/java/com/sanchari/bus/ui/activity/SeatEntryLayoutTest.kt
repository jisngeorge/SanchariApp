package com.sanchari.bus.ui.activity

import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SeatEntryLayoutTest {
    @Test
    fun fieldsKeepComfortableHeightAndPaddingInBothThemesAndLargeText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                for (scale in listOf(1f, 2f)) {
                    val configuration = Configuration(instrumentation.targetContext.resources.configuration).apply {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
                        fontScale = scale
                    }
                    val context = ContextThemeWrapper(
                        instrumentation.targetContext.createConfigurationContext(configuration),
                        R.style.Theme_SanchariApp_NoActionBar
                    )
                    val cases = listOf(
                        R.layout.item_seat_manual_booking to listOf(
                            R.id.seatNumber, R.id.boardingStop, R.id.alightingStop,
                            R.id.passengerName, R.id.passengerPhone
                        ),
                        R.layout.activity_seat_manual_entry to listOf(R.id.totalSeats),
                        R.layout.activity_seat_import to listOf(R.id.totalSeats),
                        R.layout.activity_seat_local_service to listOf(R.id.serviceName, R.id.busType),
                        R.layout.item_seat_local_stop to listOf(R.id.stopName)
                    )
                    val density = context.resources.displayMetrics.density
                    for ((layout, fields) in cases) {
                        val root = LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)
                        listOf(R.id.serviceContent, R.id.importContent).forEach {
                            root.findViewById<View>(it)?.visibility = View.VISIBLE
                        }
                        root.measure(
                            View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec((800 * density).toInt(), View.MeasureSpec.EXACTLY)
                        )
                        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
                        for (id in fields) {
                            val field = root.findViewById<TextView>(id)
                            val label = "${context.resources.getResourceEntryName(id)}, night=$night, fontScale=$scale"
                            assertTrue("$label has a 56dp input area", field.height >= (56 * density).toInt())
                            assertTrue("$label has top padding", field.paddingTop >= (16 * density).toInt())
                            assertTrue("$label has bottom padding", field.paddingBottom >= (16 * density).toInt())
                            val metrics = field.paint.fontMetricsInt
                            assertTrue("$label fits its text without clipping",
                                field.height >= metrics.bottom - metrics.top + field.compoundPaddingTop + field.compoundPaddingBottom)
                        }
                    }
                }
            }
        }
    }
}
