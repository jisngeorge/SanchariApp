package com.sanchari.bus.data.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.util.Log
import com.sanchari.bus.data.local.RecordsAccess
import com.sanchari.bus.data.local.RecordsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class CalendarReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                RecordsAccess.mutex.withLock {
                    RecordsStore(context).use { store ->
                        if (intent.action == CalendarReminders.ACTION_FIRE) {
                            CalendarReminders.deliver(context, store, intent.getLongExtra(CalendarReminders.EXTRA_TRIGGER, 0))
                        }
                        CalendarReminders.reconcile(context, store)
                    }
                }
            } catch (_: SQLiteException) {
                Log.e("CalendarReminders", "Could not read local reminders. Open Calendar to retry.")
            } catch (_: IllegalArgumentException) {
                Log.e("CalendarReminders", "Invalid local reminder. Open Calendar to review.")
            } catch (_: IllegalStateException) {
                Log.e("CalendarReminders", "Could not persist reminder delivery state. Open Calendar to retry.")
            } finally {
                pending.finish()
            }
        }
    }
}
