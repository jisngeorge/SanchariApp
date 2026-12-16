package com.sanchari.bus.ui.activity

import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToastTextLayoutTest {
    @Test
    fun shortenedMessagesFitTwoLinesAtNarrowToastWidth() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val names = setOf(
            "saved_contributions_failed", "pending_upload_failed", "pending_upload_synced",
            "update_in_progress", "database_updates_complete", "database_updates_failed",
            "contributor_save_failed", "location_settings_unavailable", "location_enter_stop",
            "location_no_map_app", "location_driving_note", "analysis_route_changed",
            "analysis_need_stops", "updates_check_failed_cached", "updates_details_unavailable",
            "stop_names_unavailable", "update_play_unavailable", "apk_saved", "apk_save_failed",
            "apk_downloads_fallback", "apk_downloads_permission", "editor_draft_save_failed",
            "editor_draft_discard_failed", "editor_draft_cleanup_failed", "editor_ambiguous_stop",
            "editor_reverse_need_stops", "editor_route_changed", "editor_loading_route",
            "editor_no_estimate", "editor_estimate_failed", "editor_times_required"
        )
        val fields = R.string::class.java.fields.filter { it.name.startsWith("toast_") || it.name in names }
        assertTrue(fields.size >= 48)
        instrumentation.runOnMainSync {
            for (fontScale in listOf(1f, 1.3f)) {
                val configuration = Configuration(context.resources.configuration).apply {
                    this.fontScale = fontScale
                }
                val configured = context.createConfigurationContext(configuration)
                for (field in fields) {
                    val view = TextView(configured).apply {
                        textSize = 14f
                        text = configured.getString(field.getInt(null), Int.MAX_VALUE)
                    }
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(
                            (240 * configured.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY
                        ),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                    assertTrue("${field.name} at font scale $fontScale needs ${view.lineCount} lines",
                        view.lineCount <= 2)
                    assertEquals(view.text.length, view.layout.getLineEnd(view.lineCount - 1))
                }
            }
        }
    }
}
