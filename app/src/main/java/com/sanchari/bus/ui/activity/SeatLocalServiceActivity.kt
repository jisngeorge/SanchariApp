package com.sanchari.bus.ui.activity

import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatLocalServices
import com.sanchari.bus.data.model.SeatLocalStop
import com.sanchari.bus.databinding.ActivitySeatLocalServiceBinding
import com.sanchari.bus.databinding.ItemSeatLocalStopBinding
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import java.util.Locale
import java.util.UUID

/**
 * Creates or edits a Seat Management local service: a private route used only for seat
 * journeys. It never changes the timetable, search or contributions.
 */
class SeatLocalServiceActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_NAMES = "stop_names"
        private const val STATE_TIMES = "stop_times"
        private const val STATE_LOADED = "service_loaded"
    }

    private lateinit var binding: ActivitySeatLocalServiceBinding
    private lateinit var serviceId: String
    private var existing = false
    private val stops = mutableListOf<SeatLocalStop>()
    private var initial: Triple<String, String, List<SeatLocalStop>>? = null
    private var stopNames = emptyList<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatLocalServiceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        val requested = intent.getStringExtra(EXTRA_LOCAL_SERVICE_ID)
        existing = requested != null
        serviceId = requested ?: savedInstanceState?.getString(EXTRA_LOCAL_SERVICE_ID) ?: UUID.randomUUID().toString()
        binding.toolbar.setTitle(if (existing) R.string.seat_local_service_edit_title else R.string.seat_local_service_title)
        if (existing) {
            binding.toolbar.inflateMenu(R.menu.menu_seat_library_item)
            binding.toolbar.setOnMenuItemClickListener { delete(); true }
        }
        binding.addStop.setOnClickListener { addStop() }
        binding.saveService.setOnClickListener { save() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (initial == null || initial == snapshot()) finish()
                else AlertDialog.Builder(this@SeatLocalServiceActivity).setMessage(R.string.seat_service_discard)
                    .setNegativeButton(R.string.seat_keep_editing, null)
                    .setPositiveButton(R.string.seat_discard) { _, _ -> finish() }.show()
            }
        })
        val restoredNames = savedInstanceState?.getStringArray(STATE_NAMES)
        val restoredTimes = savedInstanceState?.getStringArray(STATE_TIMES)
        load(savedInstanceState?.getBoolean(STATE_LOADED) == true && restoredNames != null) {
            if (restoredNames != null) {
                stops.clear()
                restoredNames.forEachIndexed { index, name ->
                    stops += SeatLocalStop(name, restoredTimes?.getOrNull(index)?.takeIf { it.isNotEmpty() })
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(EXTRA_LOCAL_SERVICE_ID, serviceId)
        if (initial != null) {
            outState.putBoolean(STATE_LOADED, true)
            outState.putStringArray(STATE_NAMES, stops.map { it.name }.toTypedArray())
            outState.putStringArray(STATE_TIMES, stops.map { it.time.orEmpty() }.toTypedArray())
        }
    }

    private fun load(restored: Boolean, restore: () -> Unit) {
        val staged = intent.getStringExtra(EXTRA_STAGED_PATH)
        runOperation({
            val options = try {
                SeatJourneyImporter.timetableOptions(applicationContext)
            } catch (e: android.database.sqlite.SQLiteException) {
                null
            }
            val service = if (existing) SeatJourneyStore(applicationContext).use { it.getLocalService(serviceId) }
                ?: throw IllegalArgumentException(getString(R.string.seat_local_service_missing)) else null
            val file = if (!existing && staged != null) SeatJourneyImporter.load(applicationContext, staged) else null
            Triple(options, service, file)
        }, failure = { finish() }) { (options, service, file) ->
            stopNames = options?.stops?.map { it.name }?.distinct().orEmpty()
            binding.busType.setAdapter(
                ArrayAdapter(this, android.R.layout.simple_list_item_1, options?.busTypes.orEmpty())
            )
            val name: String
            val type: String
            when {
                service != null -> {
                    name = service.name; type = service.busType; stops += service.stops
                }
                file != null -> {
                    stops += SeatImport.suggestedStops(file).map { SeatLocalStop(it.name, it.time) }
                    name = file.serviceName ?: listOfNotNull(stops.firstOrNull()?.name, stops.lastOrNull()?.name)
                        .distinct().joinToString(" – ")
                    type = file.busType.orEmpty()
                }
                else -> {
                    name = ""; type = ""; repeat(2) { stops += SeatLocalStop("") }
                }
            }
            initial = Triple(SeatImport.clean(name), SeatImport.clean(type), stops.toList())
            if (!restored) {
                binding.serviceName.setText(name)
                binding.busType.setText(type, false)
            } else {
                restore()
            }
            binding.serviceContent.visibility = View.VISIBLE
            binding.saveService.isEnabled = true
            renderStops()
        }
    }

    private fun snapshot() = Triple(
        SeatImport.clean(binding.serviceName.text?.toString().orEmpty()),
        SeatImport.clean(binding.busType.text?.toString().orEmpty()),
        stops.toList()
    )

    private fun renderStops(focus: Int? = null) {
        binding.serviceStops.removeAllViews()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, stopNames)
        stops.forEachIndexed { index, stop ->
            val row = ItemSeatLocalStopBinding.inflate(layoutInflater, binding.serviceStops, true)
            val label = stop.name.ifBlank { getString(R.string.seat_stop_number, index + 1) }
            row.stopNumber.text = getString(R.string.seat_stop_number, index + 1)
            row.stopName.setAdapter(adapter)
            row.stopName.setText(stop.name, false)
            row.stopName.doAfterTextChanged { text ->
                if (index in stops.indices) stops[index] = stops[index].copy(name = text?.toString().orEmpty())
                row.stopNameLayout.error = null
            }
            row.stopTime.text = stop.time?.let(TimetableTimeFormatter::format) ?: getString(R.string.seat_add_time)
            row.stopTime.contentDescription = getString(R.string.seat_time_for, label, row.stopTime.text)
            row.stopTime.setOnClickListener { pickTime(index) }
            row.clearTime.visibility = if (stop.time == null) View.INVISIBLE else View.VISIBLE
            row.clearTime.contentDescription = getString(R.string.seat_clear_time_for, label)
            row.clearTime.setOnClickListener { stops[index] = stops[index].copy(time = null); renderStops() }
            enable(row.moveUp, index > 0)
            row.moveUp.contentDescription = getString(R.string.seat_move_up, label)
            row.moveUp.setOnClickListener { move(index, index - 1) }
            enable(row.moveDown, index < stops.lastIndex)
            row.moveDown.contentDescription = getString(R.string.seat_move_down, label)
            row.moveDown.setOnClickListener { move(index, index + 1) }
            enable(row.removeStop, stops.size > 2)
            row.removeStop.contentDescription = getString(R.string.seat_remove_stop, label)
            row.removeStop.setOnClickListener { stops.removeAt(index); renderStops() }
            if (index == focus) row.stopName.post { row.stopName.requestFocus() }
        }
        binding.addStop.isEnabled = stops.size < SeatLocalServices.MAX_STOPS
    }

    private fun enable(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.3f
    }

    private fun addStop() {
        if (stops.size >= SeatLocalServices.MAX_STOPS) return
        stops += SeatLocalStop("")
        renderStops(focus = stops.lastIndex)
    }

    private fun move(from: Int, to: Int) {
        if (to !in stops.indices) return
        stops.add(to, stops.removeAt(from))
        renderStops()
    }

    private fun pickTime(index: Int) {
        val current = stops.getOrNull(index)?.time
        val hour = current?.substring(0, 2)?.toInt() ?: 8
        val minute = current?.substring(3, 5)?.toInt() ?: 0
        TimePickerDialog(this, { _, h, m ->
            if (index in stops.indices) {
                stops[index] = stops[index].copy(time = String.format(Locale.ROOT, "%02d:%02d", h, m))
                renderStops()
            }
        }, hour, minute, false).show()
    }

    private fun save() {
        if (!ready()) return
        val name = binding.serviceName.text?.toString().orEmpty()
        if (name.isBlank()) {
            binding.serviceNameLayout.error = getString(R.string.seat_enter_service_name)
            binding.serviceScroll.smoothScrollTo(0, 0)
            return
        }
        binding.serviceNameLayout.error = null
        val blank = stops.indexOfFirst { it.name.isBlank() }
        if (blank >= 0) {
            (binding.serviceStops.getChildAt(blank)?.let(ItemSeatLocalStopBinding::bind))?.let {
                it.stopNameLayout.error = getString(R.string.seat_enter_stop_name)
                it.stopName.requestFocus()
            }
            return
        }
        val service = try {
            SeatLocalServices.cleaned(serviceId, name, binding.busType.text?.toString().orEmpty(), stops)
        } catch (e: IllegalArgumentException) {
            message(e.message ?: getString(R.string.seat_error))
            return
        }
        runOperation({ SeatJourneyStore(applicationContext).use { it.saveLocalService(service) } }) { saved ->
            initial = snapshot()
            setResult(RESULT_OK, Intent().putExtra(EXTRA_LOCAL_SERVICE_ID, saved.id))
            finish()
        }
    }

    private fun delete() {
        confirm(getString(R.string.seat_local_service_delete), getString(R.string.seat_local_service_delete_confirm)) {
            runOperation({ SeatJourneyStore(applicationContext).use { it.deleteLocalService(serviceId) } }) { finish() }
        }
    }
}
