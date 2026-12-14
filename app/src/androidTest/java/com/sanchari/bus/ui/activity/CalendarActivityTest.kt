package com.sanchari.bus.ui.activity

import android.content.Intent
import android.os.SystemClock
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.DatePicker
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.TimePicker
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isNotChecked
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.R
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.local.RecordsAccess
import com.sanchari.bus.data.manager.CalendarReminders
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.hamcrest.Matcher
import com.sanchari.bus.data.manager.RecordTemplates
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the real records store; every entry it creates is removed again afterwards. */
@RunWith(AndroidJUnit4::class)
class CalendarActivityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val marker = "test-${UUID.randomUUID()}"

    @After
    fun cleanUp() {
        runBlocking {
            RecordsAccess.mutex.withLock {
                RecordsStore(context).use { store ->
                    store.writableDatabase.delete("records", "json LIKE ?", arrayOf("%$marker%"))
                    CalendarReminders.reconcile(context, store)
                }
            }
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
            onView(withId(R.id.reminderEnabled)).check(matches(isChecked())).perform(scrollTo(), click())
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

    @Test
    fun newNoteRequiresReminderTimeAndKeepsDefaultCheckboxAcrossRecreation() {
        ActivityScenario.launch(DiaryEditorActivity::class.java).use { scenario ->
            onView(withId(R.id.reminderEnabled)).check(matches(isChecked()))
            onView(withId(R.id.titleInput)).perform(replaceText(marker), closeSoftKeyboard())
            scenario.recreate()
            onView(withId(R.id.reminderEnabled)).check(matches(isChecked()))
            onView(withId(R.id.saveNote)).perform(click())
            onView(withText(R.string.diary_reminder_time_required)).inRoot(isDialog()).check(matches(isDisplayed()))
        }
    }

    @Test
    fun newTemplateRequiresEndDate() {
        val intent = Intent(context, DiaryEditorActivity::class.java).putExtra(RecordsBaseActivity.EXTRA_TEMPLATE, true)
        ActivityScenario.launch<DiaryEditorActivity>(intent).use {
            onView(withId(R.id.reminderEnabled)).perform(scrollTo(), click())
            onView(withId(R.id.titleInput)).perform(replaceText(marker), closeSoftKeyboard())
            onView(withId(R.id.saveNote)).perform(click())
            onView(withText(R.string.diary_until_required)).inRoot(isDialog()).check(matches(isDisplayed()))
        }
    }

    @Test
    fun timedNoteSavesItsDefaultEnabledReminder() {
        assumeTrue(CalendarReminders.available(context))
        val intent = Intent(context, DiaryEditorActivity::class.java)
            .putExtra(RecordsBaseActivity.EXTRA_DATE, "2099-01-01")
        ActivityScenario.launch<DiaryEditorActivity>(intent).use {
            onView(withId(R.id.timeButton)).perform(scrollTo(), click())
            onView(isAssignableFrom(TimePicker::class.java)).perform(object : ViewAction {
                override fun getConstraints(): Matcher<View> = isAssignableFrom(TimePicker::class.java)
                override fun getDescription() = "Choose note time"
                override fun perform(uiController: UiController, view: View) {
                    (view as TimePicker).apply { hour = 9; minute = 30 }
                    uiController.loopMainThreadUntilIdle()
                }
            })
            onView(withId(android.R.id.button1)).perform(click())
            onView(withId(R.id.reminderEnabled)).check(matches(isChecked()))
            onView(withId(R.id.titleInput)).perform(scrollTo(), replaceText(marker), closeSoftKeyboard())
            onView(withId(R.id.saveNote)).perform(click())
            waitFor {
                RecordsStore(context).use { store ->
                    store.recordsBetween(CalendarDate(2099, 1, 1), CalendarDate(2099, 1, 1))
                        .any { note -> note.title == marker && note.time == "09:30" && note.reminder?.minutesBefore == 0 }
                }
            }
        }
    }

    @Test
    fun editingGeneratedDayLeavesOtherDatesAndTemplateUntouched() {
        val now = System.currentTimeMillis()
        val date = CalendarDate.today()
        val template = CalendarRecord(
            id = marker, type = RecordTypes.DIARY_TEMPLATE, date = date,
            title = marker, notes = "Original", color = 4,
            recurrence = Recurrence(RecurrenceFrequency.DAILY, until = date.plusDays(2)),
            createdAt = now, updatedAt = now
        )
        RecordsStore(context).use { it.saveDiary(template, null, now) }
        val days = RecordTemplates.entries(template)
        val intent = Intent(context, DiaryEditorActivity::class.java).putExtra(RecordsBaseActivity.EXTRA_RECORD_ID, days[1].id)
        ActivityScenario.launch<DiaryEditorActivity>(intent).use { scenario ->
            onView(withId(R.id.reminderEnabled)).check(matches(isNotChecked()))
            onView(withId(R.id.notesInput)).perform(scrollTo(), replaceText("Changed $marker"), closeSoftKeyboard())
            scenario.recreate()
            onView(withId(R.id.saveNote)).perform(click())
            waitFor { RecordsStore(context).use { it.getRecord(days[1].id)?.notes == "Changed $marker" } }
        }
        RecordsStore(context).use {
            assertEquals("Original", it.getRecord(days[0].id)!!.notes)
            assertEquals("Original", it.getRecord(days[2].id)!!.notes)
            assertEquals("Original", it.getRecord(template.id)!!.notes)
            assertEquals(4, it.getRecord(days[1].id)!!.color)
        }
    }

    @Test
    fun deletingOneGeneratedDayDoesNotRemoveOtherDatesOrTheTemplate() {
        val now = System.currentTimeMillis()
        val date = CalendarDate.today()
        val template = CalendarRecord(
            id = marker, type = RecordTypes.DIARY_TEMPLATE, date = date, title = marker,
            recurrence = Recurrence(RecurrenceFrequency.DAILY, until = date.plusDays(2)),
            createdAt = now, updatedAt = now
        )
        RecordsStore(context).use { it.saveDiary(template, null, now) }
        val days = RecordTemplates.entries(template)
        val intent = Intent(context, DiaryEditorActivity::class.java).putExtra(RecordsBaseActivity.EXTRA_RECORD_ID, days[1].id)
        ActivityScenario.launch<DiaryEditorActivity>(intent).use {
            onView(withId(R.id.action_diary_delete)).perform(click())
            onView(withText(R.string.diary_delete_confirm)).inRoot(isDialog()).perform(click())
            waitFor { RecordsStore(context).use { it.getRecord(days[1].id)?.deleted == true } }
        }
        RecordsStore(context).use {
            assertTrue(it.getRecord(days[0].id)?.deleted == false)
            assertTrue(it.getRecord(days[2].id)?.deleted == false)
            assertTrue(it.getRecord(template.id)?.deleted == false)
        }
    }

    @Test
    fun creatingTemplateGeneratesExactlyTheChosenInclusiveDates() {
        val date = CalendarDate.today()
        val end = date.plusDays(2)
        val intent = Intent(context, DiaryEditorActivity::class.java)
            .putExtra(RecordsBaseActivity.EXTRA_TEMPLATE, true).putExtra(RecordsBaseActivity.EXTRA_DATE, date.toString())
        ActivityScenario.launch<DiaryEditorActivity>(intent).use {
            onView(withId(R.id.reminderEnabled)).perform(scrollTo(), click())
            onView(withId(R.id.titleInput)).perform(scrollTo(), replaceText(marker), closeSoftKeyboard())
            onView(withId(R.id.untilButton)).perform(scrollTo(), click())
            onView(isAssignableFrom(DatePicker::class.java)).perform(object : ViewAction {
                override fun getConstraints(): Matcher<View> = isAssignableFrom(DatePicker::class.java)
                override fun getDescription() = "Choose template end date"
                override fun perform(uiController: UiController, view: View) {
                    (view as DatePicker).updateDate(end.year, end.month - 1, end.day)
                    uiController.loopMainThreadUntilIdle()
                }
            })
            onView(withId(android.R.id.button1)).perform(click())
            onView(withId(R.id.saveNote)).perform(click())
            waitFor { RecordsStore(context).use { it.templates().any { template -> template.title == marker } } }
        }
        RecordsStore(context).use {
            val template = it.templates().single { template -> template.title == marker }
            val days = it.exportDocument(System.currentTimeMillis()).records.filter { record -> record.templateId == template.id }
            assertEquals(listOf(date, date.plusDays(1), end), days.map { record -> record.date })
            assertTrue(days.all { record -> record.recurrence == null && record.reminder == null })
        }
    }

    @Test
    fun differentDiaryColoursAppearAsSeparateDotsAndMatchingEntryStripes() {
        val now = System.currentTimeMillis()
        val date = CalendarDate.today()
        RecordsStore(context).use {
            for (color in 0..1) it.saveRecord(CalendarRecord(
                id = "$marker-$color", type = RecordTypes.DIARY, date = date, title = "$marker-$color",
                color = color, createdAt = now, updatedAt = now
            ))
        }
        ActivityScenario.launch(CalendarActivity::class.java).use { scenario ->
            waitFor {
                var ready = false
                scenario.onActivity { ready = it.findViewById<LinearLayout>(R.id.dayEntries).childCount >= 2 }
                ready
            }
            scenario.onActivity { activity ->
                val entries = activity.findViewById<LinearLayout>(R.id.dayEntries)
                val stripeColors = (0 until entries.childCount).map { index ->
                    (entries.getChildAt(index).findViewById<View>(R.id.recordStripe).background as ColorDrawable).color
                }.toSet()
                assertTrue(stripeColors.contains(ContextCompat.getColor(context, R.color.record_blue)))
                assertTrue(stripeColors.contains(ContextCompat.getColor(context, R.color.record_green)))
                val grid = activity.findViewById<RecyclerView>(R.id.monthGrid)
                val cell = (0 until grid.childCount).map(grid::getChildAt).first {
                    it.findViewById<TextView>(R.id.dayNumber).text.toString() == date.day.toString()
                }
                assertTrue(cell.findViewById<LinearLayout>(R.id.dayDots).childCount >= 2)
            }
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!condition() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        assertTrue(condition())
    }
}
