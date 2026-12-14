package com.sanchari.bus.data.local

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sanchari.bus.data.manager.CalendarReminders
import com.sanchari.bus.data.manager.ReminderSchedule
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.Reminder
import com.sanchari.bus.data.model.RecordsDocument
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Grant notifications and Alarms & reminders access on the test device before running. */
@RunWith(AndroidJUnit4::class)
class CalendarRemindersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "alarm-test-${UUID.randomUUID()}"
    private val previousDelivery = context.getSharedPreferences("CalendarReminderDelivery", 0).getLong("last_trigger", 0)

    @After
    fun cleanUp() {
        runBlocking {
            RecordsAccess.mutex.withLock {
                RecordsStore(context).use { store ->
                    store.writableDatabase.delete("records", "id = ?", arrayOf(id))
                    CalendarReminders.cancelNotification(context, id)
                    for (suffix in 0..2) CalendarReminders.cancelNotification(context, "$id-$suffix")
                    CalendarReminders.reconcile(context, store)
                }
            }
        }
        context.deleteDatabase("$id.db")
        context.getSharedPreferences("CalendarReminderDelivery", 0).edit().putLong("last_trigger", previousDelivery).commit()
    }

    @Test
    fun actualExactAlarmPostsPrivateNotificationWithoutForegroundActivity() {
        assumeTrue(CalendarReminders.available(context))
        val target = Calendar.getInstance().apply {
            add(Calendar.MINUTE, 1)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val note = CalendarRecord(
            id, RecordTypes.DIARY, CalendarDate.of(target),
            time = "%02d:%02d".format(Locale.ROOT, target.get(Calendar.HOUR_OF_DAY), target.get(Calendar.MINUTE)),
            title = "Fictional reminder test", notes = "Test only",
            reminder = Reminder(0), createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis()
        )
        runBlocking {
            RecordsAccess.mutex.withLock {
                RecordsStore(context).use {
                    it.saveDiary(note, null, System.currentTimeMillis())
                    assertTrue(CalendarReminders.reconcile(context, it))
                }
            }
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val deadline = SystemClock.uptimeMillis() + 75_000
        while (manager.activeNotifications.none { it.tag == id } && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(200)
        }
        val notification = manager.activeNotifications.firstOrNull { it.tag == id }?.notification
        assertNotNull("The exact alarm must post a notification", notification)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification!!.visibility)
        assertNotNull(notification.publicVersion)
        assertNotNull(notification.contentIntent)
        assertEquals("Fictional reminder test", notification.extras.getString(Notification.EXTRA_TITLE))
    }

    @Test
    fun delayedAlarmDeliversAllDueNotesAndImportDeletionClearsPostedNotification() {
        assumeTrue(CalendarReminders.available(context))
        val date = CalendarDate(2099, 1, 1)
        val trigger = ReminderSchedule.trigger(date, "10:00", 0, TimeZone.getDefault())
        val now = trigger + 3 * 60_000
        val manager = context.getSystemService(NotificationManager::class.java)
        RecordsStore(context, "$id.db").use { store ->
            for (minute in 0..2) store.saveRecord(CalendarRecord(
                "$id-$minute", RecordTypes.DIARY, date, time = "10:0$minute",
                title = "Fictional delayed reminder", reminder = Reminder(0), createdAt = 0, updatedAt = 0
            ))
            CalendarReminders.deliver(context, store, trigger, now)
            assertEquals(3, manager.activeNotifications.count { it.tag?.startsWith("$id-") == true })
            CalendarReminders.deliver(context, store, trigger, now)
            assertEquals(3, manager.activeNotifications.count { it.tag?.startsWith("$id-") == true })
            val removed = store.getRecord("$id-1")!!.copy(deleted = true, updatedAt = 1_000)
            store.import(RecordsDocument(emptyList(), listOf(removed)))
            CalendarReminders.reconcile(context, store, now)
            assertEquals(2, manager.activeNotifications.count { it.tag?.startsWith("$id-") == true })
        }
    }
}
