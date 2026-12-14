package com.sanchari.bus.ui.activity

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.sanchari.bus.R
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.local.RecordsAccess
import com.sanchari.bus.data.manager.CalendarReminders
import com.sanchari.bus.data.manager.RecordTemplates
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.RecordTypes
import java.io.IOException
import java.text.DateFormat
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared helpers for calendar record pages. Store operations are serialized across pages. */
abstract class RecordsBaseActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_RECORD_ID = "records_record_id"
        const val EXTRA_DATE = "records_date"
        const val EXTRA_TEMPLATE = "records_template"
        val RECORD_COLORS = intArrayOf(
            R.color.record_blue, R.color.record_green, R.color.record_purple, R.color.record_orange,
            R.color.record_teal, R.color.record_pink, R.color.record_indigo, R.color.record_brown
        )
    }

    private var reminderAccessAction: (() -> Unit)? = null
    private var reminderWithoutAction: (() -> Unit)? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = reminderAccessAction
        if (granted && action != null) ensureReminderAccess(action, reminderWithoutAction)
        else message(getString(R.string.calendar_reminders_blocked))
    }
    private val reminderSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val action = reminderAccessAction
        if (action != null && CalendarReminders.available(this)) action()
        else if (action != null) message(getString(R.string.calendar_reminders_blocked))
        reminderAccessAction = null
        reminderWithoutAction = null
    }

    protected fun ensureReminderAccess(action: () -> Unit, withoutReminder: (() -> Unit)? = null) {
        if (CalendarReminders.available(this)) {
            action()
            return
        }
        val notifications = !CalendarReminders.notificationsAllowed(this)
        val dialog = AlertDialog.Builder(this).setTitle(R.string.calendar_reminder_access)
            .setMessage(if (notifications) R.string.calendar_notification_access else R.string.calendar_alarm_access)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.calendar_allow_reminders) { _, _ ->
                reminderAccessAction = action
                reminderWithoutAction = withoutReminder
                val access = getSharedPreferences("CalendarReminderAccess", MODE_PRIVATE)
                if (notifications && Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    (!access.getBoolean("notifications_requested", false) ||
                        shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                    access.edit().putBoolean("notifications_requested", true).apply()
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    val intent = if (notifications && Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    else if (notifications) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    else Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
                    try {
                        reminderSettings.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        message(getString(R.string.calendar_reminder_settings_missing))
                    }
                }
            }
        if (withoutReminder != null) dialog.setNeutralButton(R.string.calendar_save_without_reminder) { _, _ -> withoutReminder() }
        dialog.show()
    }

    /** Reads from the store on IO without marking the page busy (used for reloads that may be superseded). */
    protected suspend fun <T> readStore(operation: (RecordsStore) -> T): T = withContext(Dispatchers.IO) {
        RecordsAccess.mutex.withLock { RecordsStore(applicationContext).use(operation) }
    }

    protected var busy = false
        private set

    protected fun ready(): Boolean {
        if (busy) message(getString(R.string.calendar_processing))
        return !busy
    }

    /** Runs [operation] against the records store on IO, then [success] on the main thread. */
    protected fun <T> runOperation(
        operation: suspend (RecordsStore) -> T,
        failure: (() -> Unit)? = null,
        success: (T) -> Unit
    ) {
        if (!ready()) return
        setBusy(true)
        lifecycleScope.launch {
            val error: String? = try {
                val result = withContext(Dispatchers.IO + NonCancellable) {
                    RecordsAccess.mutex.withLock {
                        RecordsStore(applicationContext).use { store ->
                            operation(store).also {
                                if (store.changed) CalendarReminders.reconcile(applicationContext, store)
                            }
                        }
                    }
                }
                setBusy(false)
                success(result)
                null
            } catch (e: IllegalArgumentException) {
                e.message ?: getString(R.string.calendar_error)
            } catch (e: IOException) {
                e.message ?: getString(R.string.calendar_file_error)
            } catch (e: SQLiteException) {
                getString(R.string.calendar_error)
            } catch (e: SecurityException) {
                getString(R.string.calendar_file_error)
            } catch (e: IllegalStateException) {
                getString(R.string.calendar_error)
            }
            if (error != null) {
                setBusy(false)
                message(error)
                failure?.invoke()
            }
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        findViewById<View>(R.id.recordsProgress)?.visibility = if (value) View.VISIBLE else View.GONE
    }

    protected fun message(text: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    protected fun typeLabel(type: String): String = when (type) {
        RecordTypes.DIARY -> getString(R.string.record_type_diary)
        RecordTypes.MAINTENANCE -> getString(R.string.record_type_maintenance)
        RecordTypes.REVENUE -> getString(R.string.record_type_revenue)
        RecordTypes.PAYMENT -> getString(R.string.record_type_payment)
        else -> type
    }

    protected fun typeColor(type: String): Int = ContextCompat.getColor(
        this,
        when (type) {
            RecordTypes.DIARY -> R.color.record_diary
            RecordTypes.MAINTENANCE -> R.color.record_maintenance
            RecordTypes.REVENUE -> R.color.record_revenue
            RecordTypes.PAYMENT -> R.color.record_payment
            else -> R.color.record_other
        }
    )

    protected fun recordColor(record: CalendarRecord): Int =
        if (record.type == RecordTypes.DIARY || record.type == RecordTypes.DIARY_TEMPLATE || record.color != null) {
            ContextCompat.getColor(this, RECORD_COLORS[RecordTemplates.colorIndex(record)])
        } else typeColor(record.type)

    protected fun toCalendar(date: CalendarDate): Calendar = Calendar.getInstance().apply {
        clear()
        set(date.year, date.month - 1, date.day)
    }

    protected fun formatDate(date: CalendarDate, style: Int = DateFormat.FULL): String =
        DateFormat.getDateInstance(style).format(toCalendar(date).time)
}
