package com.sanchari.bus.ui.activity

import android.database.sqlite.SQLiteException
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.local.StoredSeatJourney
import com.sanchari.bus.data.manager.SeatAvailability
import com.sanchari.bus.data.model.SeatAssignment
import com.sanchari.bus.data.model.SeatAssignmentKind
import com.sanchari.bus.data.model.SeatAssignmentStatus
import com.sanchari.bus.data.model.SeatJourney
import com.sanchari.bus.data.model.SeatVisit
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared helpers for Seat Management pages. Operations are serialized across pages. */
abstract class SeatBaseActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_JOURNEY_ID = "seat_journey_id"
        const val EXTRA_SEAT = "seat_label"
        const val EXTRA_FROM = "seat_from"
        const val EXTRA_TO = "seat_to"
        const val EXTRA_ASSIGNMENT_ID = "seat_assignment_id"
        const val EXTRA_STAGED_PATH = "seat_staged_path"
        const val EXTRA_MANUAL_ENTRY = "seat_manual_entry"
        /** True when a library page is opened to choose an item for the import page. */
        const val EXTRA_PICK = "seat_pick"
        const val EXTRA_PLAN_ID = "seat_plan_id"
        const val EXTRA_PLAN_NAME = "seat_plan_name"
        const val EXTRA_PLAN_LAYOUT = "seat_plan_layout"
        const val EXTRA_PLAN_SAVED = "seat_plan_saved"
        const val EXTRA_BOOKED_SEATS = "seat_booked_seats"
        const val EXTRA_SEAT_COUNT = "seat_count"
        const val EXTRA_SERVICE_ID = "seat_service_id"
        const val EXTRA_LOCAL_SERVICE_ID = "seat_local_service_id"
        private val operationMutex = Mutex()
    }

    /** Asks for one line of text; [accept] returns an error message to keep the dialog open, or null to close it. */
    protected fun askText(title: String, hint: String, value: String, maxLength: Int, accept: (String) -> String?) {
        if (!ready()) return
        val layout = com.google.android.material.textfield.TextInputLayout(this).apply { this.hint = hint }
        val field = com.google.android.material.textfield.TextInputEditText(layout.context).apply {
            setText(value)
            setSelection(value.length)
            isSingleLine = true
            filters = arrayOf(android.text.InputFilter.LengthFilter(maxLength))
        }
        layout.addView(field)
        val frame = android.widget.FrameLayout(this).apply {
            val padding = (24 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 3, padding, 0)
            addView(layout)
        }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(frame)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val error = accept(field.text?.toString().orEmpty())
                if (error == null) dialog.dismiss() else layout.error = error
            }
        }
        dialog.show()
    }

    protected var busy = false
        private set

    protected fun setupToolbar(toolbar: MaterialToolbar) {
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    }

    protected fun ready(): Boolean {
        if (busy) message(getString(R.string.seat_processing))
        return !busy
    }

    /** Runs [operation] on IO, then [success] on the main thread; failures are shown to the conductor. */
    protected fun <T> runOperation(operation: suspend () -> T, failure: (() -> Unit)? = null, success: (T) -> Unit) {
        if (!ready()) return
        setBusy(true)
        lifecycleScope.launch {
            val error: String? = try {
                val result = withContext(Dispatchers.IO) { operationMutex.withLock { operation() } }
                setBusy(false)
                success(result)
                null
            } catch (e: IllegalArgumentException) {
                e.message ?: getString(R.string.seat_error)
            } catch (e: IOException) {
                e.message ?: getString(R.string.seat_unknown_error)
            } catch (e: SQLiteException) {
                getString(R.string.seat_unknown_error)
            } catch (e: SecurityException) {
                getString(R.string.seat_file_permission_error)
            } catch (e: IllegalStateException) {
                getString(R.string.seat_unknown_error)
            }
            if (error != null) {
                setBusy(false)
                message(error)
                failure?.invoke()
            }
        }
    }

    protected fun mutate(
        journeyId: String,
        transform: (SeatJourney) -> SeatJourney,
        success: (StoredSeatJourney) -> Unit
    ) {
        runOperation({ SeatJourneyStore(applicationContext).use { it.update(journeyId, transform) } }, success = success)
    }

    private fun setBusy(value: Boolean) {
        busy = value
        findViewById<View>(R.id.seatProgress)?.visibility = if (value) View.VISIBLE else View.GONE
    }

    protected fun message(text: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()
    }

    protected fun confirm(title: String, text: String, action: () -> Unit) {
        if (!ready()) return
        AlertDialog.Builder(this).setTitle(title).setMessage(text)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.seat_confirm) { _, _ -> action() }.show()
    }

    protected fun visitTime(visit: SeatVisit): String {
        val arrival = visit.arrivalTime?.let(TimetableTimeFormatter::format)
        val departure = visit.departureTime?.let(TimetableTimeFormatter::format)
        return when {
            arrival == null && departure == null -> "--:--"
            arrival == null || arrival == departure -> departure ?: "--:--"
            departure == null -> arrival
            else -> "$arrival – $departure"
        }
    }

    /** Numbered stop label, so repeated visits to a place stay distinguishable. */
    protected fun visitLabel(journey: SeatJourney, index: Int): String {
        val visit = journey.visits[index]
        return getString(R.string.seat_stop_label, index + 1, visit.name, visitTime(visit))
    }

    protected fun stopName(journey: SeatJourney, index: Int): String = journey.visits[index].name

    protected fun statusLabel(status: SeatAssignmentStatus): String = getString(
        when (status) {
            SeatAssignmentStatus.PENDING -> R.string.seat_pending
            SeatAssignmentStatus.BOARDED -> R.string.seat_onboard
            SeatAssignmentStatus.ALIGHTED -> R.string.seat_alighted_status
            SeatAssignmentStatus.NO_SHOW -> R.string.seat_no_show_status
            SeatAssignmentStatus.CANCELLED -> R.string.seat_cancelled_status
        }
    )

    protected fun warningLabel(warning: SeatAvailability.SeatWarning): String = getString(
        when (warning) {
            SeatAvailability.SeatWarning.OVERDUE_PENDING -> R.string.seat_overdue_pending
            SeatAvailability.SeatWarning.OVERDUE_ONBOARD -> R.string.seat_overdue_onboard
            SeatAvailability.SeatWarning.INCONSISTENT -> R.string.seat_inconsistent
        }
    )

    protected fun assignmentTitle(assignment: SeatAssignment): String =
        if (assignment.kind == SeatAssignmentKind.WALK_ON) getString(R.string.seat_walk_on)
        else getString(R.string.seat_booking_title, assignment.id)

    protected fun journeySubtitle(stored: StoredSeatJourney): String =
        listOf(stored.operatingDate, stored.busType).filter { it.isNotBlank() }.joinToString(" · ")

    protected fun loadJourney(journeyId: String, success: (StoredSeatJourney) -> Unit) {
        runOperation({
            SeatJourneyStore(applicationContext).use { it.get(journeyId) }
                ?: throw IllegalArgumentException(getString(R.string.seat_journey_missing))
        }, failure = { finish() }, success = success)
    }

    /** Fill and outline colours for a seat status. */
    protected fun statusColors(status: SeatAvailability.SeatStatus): Pair<Int, Int> = when (status) {
        SeatAvailability.SeatStatus.FREE -> R.color.seat_free to R.color.seat_free_outline
        SeatAvailability.SeatStatus.PARTLY_FREE -> R.color.seat_partly_free to R.color.seat_partly_free_outline
        SeatAvailability.SeatStatus.BOOKED -> R.color.seat_booked to R.color.seat_booked_outline
        SeatAvailability.SeatStatus.OCCUPIED -> R.color.seat_occupied to R.color.seat_occupied_outline
        SeatAvailability.SeatStatus.ATTENTION -> R.color.seat_attention to R.color.seat_attention_outline
        SeatAvailability.SeatStatus.ENDED -> R.color.seat_ended to R.color.seat_ended_outline
    }

    protected fun statusName(status: SeatAvailability.SeatStatus): String = getString(
        when (status) {
            SeatAvailability.SeatStatus.FREE -> R.string.seat_status_free
            SeatAvailability.SeatStatus.PARTLY_FREE -> R.string.seat_status_partly_free
            SeatAvailability.SeatStatus.BOOKED -> R.string.seat_status_booked
            SeatAvailability.SeatStatus.OCCUPIED -> R.string.seat_status_occupied
            SeatAvailability.SeatStatus.ATTENTION -> R.string.seat_status_attention
            SeatAvailability.SeatStatus.ENDED -> R.string.seat_status_ended
        }
    )

    /** Full sentence describing a seat's state for the selected segment. */
    protected fun stateDescription(journey: SeatJourney, state: SeatAvailability.SeatState, from: Int, to: Int): String {
        val name = { index: Int? -> index?.let { stopName(journey, it) } }
        return when (state.status) {
            SeatAvailability.SeatStatus.FREE -> getString(
                R.string.seat_desc_free, stopName(journey, from), name(state.freeUntil) ?: stopName(journey, to)
            )
            SeatAvailability.SeatStatus.PARTLY_FREE -> getString(
                R.string.seat_desc_partly_free, stopName(journey, from), name(state.freeUntil).orEmpty()
            )
            SeatAvailability.SeatStatus.BOOKED, SeatAvailability.SeatStatus.OCCUPIED -> {
                val base = getString(
                    if (state.status == SeatAvailability.SeatStatus.BOOKED) R.string.seat_desc_booked
                    else R.string.seat_desc_occupied,
                    state.holder?.let { stopName(journey, it.alightingVisit) } ?: "–"
                )
                name(state.nextFree)?.let { "$base ${getString(R.string.seat_desc_free_again, it)}" } ?: base
            }
            SeatAvailability.SeatStatus.ATTENTION -> getString(R.string.seat_desc_attention)
            SeatAvailability.SeatStatus.ENDED -> getString(R.string.seat_desc_ended)
        }
    }
}
