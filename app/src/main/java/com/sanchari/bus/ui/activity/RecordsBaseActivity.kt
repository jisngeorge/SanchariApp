package com.sanchari.bus.ui.activity

import android.database.sqlite.SQLiteException
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.sanchari.bus.R
import com.sanchari.bus.data.local.RecordsStore
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.RecordTypes
import java.io.IOException
import java.text.DateFormat
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared helpers for calendar record pages. Store operations are serialized across pages. */
abstract class RecordsBaseActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_RECORD_ID = "records_record_id"
        const val EXTRA_DATE = "records_date"
        private val operationMutex = Mutex()
    }

        /** Reads from the store on IO without marking the page busy (used for reloads that may be superseded). */
        protected suspend fun <T> readStore(operation: (RecordsStore) -> T): T = withContext(Dispatchers.IO) {
            operationMutex.withLock { RecordsStore(applicationContext).use(operation) }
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
                val result = withContext(Dispatchers.IO) {
                    operationMutex.withLock { RecordsStore(applicationContext).use { operation(it) } }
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

    protected fun toCalendar(date: CalendarDate): Calendar = Calendar.getInstance().apply {
        clear()
        set(date.year, date.month - 1, date.day)
    }

    protected fun formatDate(date: CalendarDate, style: Int = DateFormat.FULL): String =
        DateFormat.getDateInstance(style).format(toCalendar(date).time)
}
