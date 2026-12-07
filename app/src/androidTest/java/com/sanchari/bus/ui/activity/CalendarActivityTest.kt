package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the real records store; every entry it creates is removed again afterwards. */
@RunWith(AndroidJUnit4::class)
class CalendarActivityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val marker = "test-${UUID.randomUUID()}"

    @After
    fun cleanUp() {
        RecordsStore(context).use { store ->
            store.writableDatabase.delete("records", "json LIKE ?", arrayOf("%$marker%"))
        }
    }

    @Test
    fun showsTodaysNoteAndOpensItInTheEditor() {
        val now = System.currentTimeMillis()
        RecordsStore(context).use {
            it.saveRecord(
                CalendarRecord(
                    id = marker, type = RecordTypes.DIARY, date = CalendarDate.today(),
                    title = "Title $marker", notes = "Notes", createdAt = now, updatedAt = now
                )
            )
        }
        ActivityScenario.launch(CalendarActivity::class.java).use {
            onView(withText("Title $marker")).perform(scrollTo()).check(matches(isDisplayed())).perform(click())
            onView(withId(R.id.titleInput)).check(matches(withText("Title $marker")))
        }
    }

    @Test
    fun editorSavesANewNoteForTheChosenDate() {
        val intent = Intent(context, DiaryEditorActivity::class.java)
            .putExtra(RecordsBaseActivity.EXTRA_DATE, "2026-05-17")
        ActivityScenario.launch<DiaryEditorActivity>(intent).use {
            onView(withId(R.id.titleInput)).perform(replaceText("Saved $marker"), closeSoftKeyboard())
            onView(withId(R.id.tagsInput)).perform(scrollTo(), replaceText("trip, fuel , trip"), closeSoftKeyboard())
            onView(withId(R.id.saveNote)).perform(click())
        }
        var saved: CalendarRecord? = null
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (saved == null && SystemClock.uptimeMillis() < deadline) {
            saved = RecordsStore(context).use { store ->
                store.recordsBetween(CalendarDate(2026, 5, 17), CalendarDate(2026, 5, 17))
                    .firstOrNull { it.title == "Saved $marker" }
            }
            if (saved == null) SystemClock.sleep(100)
        }
        assertNotNull(saved)
        assertEquals(listOf("trip", "fuel"), saved!!.tags)
        assertEquals(RecordTypes.DIARY, saved.type)
    }
}
