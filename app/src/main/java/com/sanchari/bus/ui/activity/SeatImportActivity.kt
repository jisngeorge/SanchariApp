package com.sanchari.bus.ui.activity

import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import com.sanchari.bus.R
import com.sanchari.bus.data.local.SeatJourneyImporter
import com.sanchari.bus.data.local.SeatJourneyStore
import com.sanchari.bus.data.manager.SeatBookingData
import com.sanchari.bus.data.manager.SeatImport
import com.sanchari.bus.data.manager.SeatPlans
import com.sanchari.bus.data.model.SeatLayout
import com.sanchari.bus.data.model.SeatLocalService
import com.sanchari.bus.data.model.SeatPlan
import com.sanchari.bus.data.model.SeatVisit
import com.sanchari.bus.databinding.ActivitySeatImportBinding
import com.sanchari.bus.databinding.ItemSeatStopMappingBinding
import com.sanchari.bus.ui.helper.SeatPlanGrid
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.serialization.json.Json

/**
 * Imports a booking file containing passengers and seats. The conductor confirms the date,
 * the seat count and plan, links a timetable service or a local service, and matches
 * the file's stop names to that route. Nothing in the file needs Sanchari IDs.
 */
class SeatImportActivity : SeatBaseActivity() {
    companion object {
        private const val STATE_PATH = "staged_path"
        private const val STATE_PICKER_SHOWN = "picker_shown"
        private const val STATE_DATE = "journey_date"
        private const val STATE_LAYOUT = "plan_layout"
        private const val STATE_PLAN_NAME = "plan_name"
        private const val STATE_ROUTE_KIND = "route_kind"
        private const val STATE_ROUTE_ID = "route_id"
        private const val STATE_OVERRIDE_KEYS = "override_keys"
        private const val STATE_OVERRIDE_NAMES = "override_names"
        private const val ROUTE_TIMETABLE = "timetable"
        private const val ROUTE_LOCAL = "local"
    }

    private lateinit var binding: ActivitySeatImportBinding
    private var stagedPath: String? = null
    private var pickerShown = false
    private var date: String? = null
    private var layout: SeatLayout? = null
    private var planName: String? = null
    private var routeKind: String? = null
    private var routeId: String? = null
    private val overrides = linkedMapOf<String, String>()

    private var data: SeatBookingData? = null
    private var savedPlans = emptyList<SeatPlan>()
    private var linked: SeatJourneyImporter.LinkedRoute? = null
    private var local: SeatLocalService? = null
    private var suppressTotal = false

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) stage(uri) else if (stagedPath == null) finish()
    }
    private val planPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::applyPlan)
    private val servicePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getStringExtra(EXTRA_SERVICE_ID)
        if (result.resultCode == RESULT_OK && id != null) selectRoute(ROUTE_TIMETABLE, id)
    }
    private val localPicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val id = result.data?.getStringExtra(EXTRA_LOCAL_SERVICE_ID)
        if (result.resultCode == RESULT_OK && id != null) selectRoute(ROUTE_LOCAL, id)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeatImportBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar(binding.toolbar)
        val manual = intent.getBooleanExtra(EXTRA_MANUAL_ENTRY, false)
        if (manual) {
            binding.toolbar.setTitle(R.string.seat_manual_setup)
            binding.chooseAnotherFile.visibility = View.GONE
        }
        stagedPath = intent.getStringExtra(EXTRA_STAGED_PATH)
        if (manual) {
            intent.getStringExtra(EXTRA_SERVICE_ID)?.let {
                routeKind = ROUTE_TIMETABLE
                routeId = it
            }
        }
        savedInstanceState?.let { state ->
            stagedPath = state.getString(STATE_PATH)
            pickerShown = state.getBoolean(STATE_PICKER_SHOWN)
            date = state.getString(STATE_DATE)
            layout = state.getString(STATE_LAYOUT)?.let(::decode)
            planName = state.getString(STATE_PLAN_NAME)
            routeKind = state.getString(STATE_ROUTE_KIND)
            routeId = state.getString(STATE_ROUTE_ID)
            val keys = state.getStringArray(STATE_OVERRIDE_KEYS).orEmpty()
            val names = state.getStringArray(STATE_OVERRIDE_NAMES).orEmpty()
            keys.zip(names).forEach { (key, name) -> overrides[key] = name }
        }
        binding.chooseAnotherFile.setOnClickListener { if (ready()) openPicker() }
        binding.journeyDate.setOnClickListener { pickDate() }
        binding.totalSeats.doAfterTextChanged { if (!suppressTotal && data != null) totalChanged() }
        binding.choosePlan.setOnClickListener { choosePlan() }
        binding.editPlan.setOnClickListener { editPlan() }
        binding.linkService.setOnClickListener { openRoutePicker(ROUTE_TIMETABLE) }
        binding.useLocalService.setOnClickListener { openRoutePicker(ROUTE_LOCAL) }
        binding.createJourney.setOnClickListener { create() }
        when {
            stagedPath != null -> refresh()
            !pickerShown -> openPicker()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PATH, stagedPath)
        outState.putBoolean(STATE_PICKER_SHOWN, pickerShown)
        outState.putString(STATE_DATE, date)
        outState.putString(STATE_LAYOUT, layout?.let(::encode))
        outState.putString(STATE_PLAN_NAME, planName)
        outState.putString(STATE_ROUTE_KIND, routeKind)
        outState.putString(STATE_ROUTE_ID, routeId)
        outState.putStringArray(STATE_OVERRIDE_KEYS, overrides.keys.toTypedArray())
        outState.putStringArray(STATE_OVERRIDE_NAMES, overrides.values.toTypedArray())
    }

    override fun onDestroy() {
        if (isFinishing) SeatJourneyImporter.discard(applicationContext, stagedPath)
        super.onDestroy()
    }

    private fun encode(layout: SeatLayout) = Json.encodeToString(SeatLayout.serializer(), layout)
    private fun decode(text: String) = Json.decodeFromString(SeatLayout.serializer(), text)

    // ---- File ----

    private fun openPicker() {
        pickerShown = true
        try {
            filePicker.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
        } catch (e: android.content.ActivityNotFoundException) {
            message(getString(R.string.seat_no_file_picker))
            if (stagedPath == null) binding.root.post { finish() }
        }
    }

    private fun stage(uri: Uri) {
        runOperation({
            val staged = SeatJourneyImporter.stage(applicationContext, uri)
            staged to SeatJourneyStore(applicationContext).use { it.listPlans() }
        }, failure = { showFailureActions() }) { (staged, plans) ->
            SeatJourneyImporter.discard(applicationContext, stagedPath)
            stagedPath = staged.path
            savedPlans = plans
            overrides.clear()
            date = null
            layout = null
            planName = null
            loaded(staged.data, fresh = true)
        }
    }

    /** Shown when the very first file failed, so the conductor can choose another or leave. */
    private fun showFailureActions() {
        if (stagedPath != null || isFinishing) return
        AlertDialog.Builder(this).setMessage(R.string.seat_choose_file_again)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(R.string.seat_choose_file) { _, _ -> openPicker() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun refresh() {
        val path = stagedPath ?: return
        val kind = routeKind
        val id = routeId
        runOperation({
            val file = SeatJourneyImporter.load(applicationContext, path)
            val plans = SeatJourneyStore(applicationContext).use { it.listPlans() }
            Triple(file, plans, loadRoute(kind, id))
        }, failure = {
            if (data == null) {
                SeatJourneyImporter.discard(applicationContext, stagedPath)
                stagedPath = null
                showFailureActions()
            }
        }) { (file, plans, route) ->
            savedPlans = plans
            applyRoute(kind, id, route)
            loaded(file, fresh = layout == null && date == null)
        }
    }

    private fun loaded(file: SeatBookingData, fresh: Boolean) {
        data = file
        if (date == null) date = file.date ?: today()
        if (fresh) {
            val stated = file.statedSeats
            when {
                file.layout != null -> { layout = file.layout; planName = getString(R.string.seat_plan_from_file) }
                stated != null -> suggestPlan(stated)
            }
            setTotal(stated ?: layout?.let(SeatPlans::seatCount))
        }
        binding.importContent.visibility = View.VISIBLE
        render()
    }

    private fun summary(file: SeatBookingData): String {
        val lines = mutableListOf<String>()
        if (intent.getBooleanExtra(EXTRA_MANUAL_ENTRY, false)) lines += getString(R.string.seat_manual_summary)
        file.serviceName?.let { lines += getString(R.string.seat_file_service, it) }
        file.busType?.let { lines += getString(R.string.seat_file_bus_type, it) }
        file.departureTime?.let { lines += getString(R.string.seat_file_departure, TimetableTimeFormatter.format(it)) }
        file.vehicleNumber?.let { lines += getString(R.string.seat_file_vehicle, it) }
        lines += getString(R.string.seat_file_bookings, file.bookings.size)
        lines += getString(R.string.seat_file_booked_seats, file.bookedSeats.size)
        lines += getString(R.string.seat_file_stops, file.bookingStopNames.size)
        lines += file.statedSeats?.let { getString(R.string.seat_file_total, it) } ?: getString(R.string.seat_file_no_total)
        return lines.joinToString("\n")
    }

    // ---- Date ----

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Calendar.getInstance().time)

    private fun pickDate() {
        if (!ready()) return
        val calendar = Calendar.getInstance()
        date?.let { value ->
            SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).parse(value)?.let { calendar.time = it }
        }
        DatePickerDialog(this, { _, year, month, day ->
            date = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day)
            render()
        }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun dateLabel(value: String?): String {
        val parsed = value?.let {
            try {
                SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { isLenient = false }.parse(it)
            } catch (e: java.text.ParseException) {
                null
            }
        } ?: return getString(R.string.seat_choose_date)
        return DateFormat.getDateInstance(DateFormat.FULL).format(parsed)
    }

    // ---- Seats ----

    private fun total(): Int? = binding.totalSeats.text?.toString()?.trim()?.toIntOrNull()

    private fun setTotal(value: Int?) {
        suppressTotal = true
        binding.totalSeats.setText(value?.toString().orEmpty())
        suppressTotal = false
    }

    private fun totalChanged() {
        val total = total()
        if (total != null && total in 1..SeatImport.MAX_SEATS && layout?.let(SeatPlans::seatCount) != total) {
            suggestPlan(total)
        }
        render()
    }

    private fun suggestPlan(count: Int) {
        val file = data ?: return
        val suggested = SeatPlans.suggested(count, savedPlans.map { it.layout }, file.bookedSeats)
        layout = suggested
        planName = when (suggested) {
            SeatPlans.default49() -> getString(R.string.seat_plan_default_49)
            SeatPlans.default40() -> getString(R.string.seat_plan_default_40)
            else -> savedPlans.firstOrNull { it.layout == suggested }?.name ?: getString(R.string.seat_plan_standard_grid)
        }
    }

    private fun seatProblem(file: SeatBookingData): String? = totalProblem(file) ?: planProblem(file)

    private fun totalProblem(file: SeatBookingData): String? {
        val total = total()
        val stated = file.statedSeats
        return when {
            total == null -> getString(R.string.seat_enter_total)
            total !in 1..SeatImport.MAX_SEATS -> getString(R.string.seat_total_range, SeatImport.MAX_SEATS)
            stated != null && stated != total -> getString(R.string.seat_total_file_mismatch, stated)
            total < file.bookedSeats.size -> getString(R.string.seat_total_too_small, file.bookedSeats.size)
            else -> null
        }
    }

    private fun planProblem(file: SeatBookingData): String? {
        val total = total()
        val plan = layout
        return when {
            plan == null -> getString(R.string.seat_choose_a_plan)
            SeatPlans.seatCount(plan) != total -> getString(R.string.seat_plan_count_differs, SeatPlans.seatCount(plan), total)
            else -> SeatPlans.missingSeats(plan, file.bookedSeats).takeIf { it.isNotEmpty() }
                ?.let { getString(R.string.seat_plan_missing_booked, it.joinToString()) }
        }
    }

    private fun choosePlan() {
        val file = data ?: return
        if (!ready()) return
        val intent = Intent(this, SeatPlansActivity::class.java)
            .putExtra(EXTRA_PICK, true)
            .putExtra(EXTRA_BOOKED_SEATS, file.bookedSeats.toTypedArray())
        (file.statedSeats ?: total())?.let { intent.putExtra(EXTRA_SEAT_COUNT, it) }
        planPicker.launch(intent)
    }

    private fun editPlan() {
        val file = data ?: return
        if (!ready()) return
        val start = layout ?: SeatPlans.default49()
        val intent = Intent(this, SeatPlanEditorActivity::class.java)
            .putExtra(EXTRA_PICK, true)
            .putExtra(EXTRA_PLAN_LAYOUT, encode(start))
            .putExtra(EXTRA_PLAN_NAME, if (layout == null) getString(R.string.seat_plan_default_49) else planName.orEmpty())
            .putExtra(EXTRA_BOOKED_SEATS, file.bookedSeats.toTypedArray())
        (file.statedSeats ?: total())?.let { intent.putExtra(EXTRA_SEAT_COUNT, it) }
        planPicker.launch(intent)
    }

    private fun applyPlan(result: ActivityResult) {
        val intent = result.data ?: return
        if (result.resultCode != RESULT_OK) return
        val chosen = intent.getStringExtra(EXTRA_PLAN_LAYOUT)?.let(::decode) ?: return
        layout = chosen
        planName = intent.getStringExtra(EXTRA_PLAN_NAME)
        setTotal(SeatPlans.seatCount(chosen))
        // Saved plans may have changed in the library or editor.
        runOperation({ SeatJourneyStore(applicationContext).use { it.listPlans() } }) { plans ->
            savedPlans = plans
            render()
        }
        render()
    }

    // ---- Route ----

    private suspend fun loadRoute(kind: String?, id: String?): Any? = when {
        id == null -> null
        kind == ROUTE_TIMETABLE -> SeatJourneyImporter.timetableService(applicationContext, id)
        kind == ROUTE_LOCAL -> SeatJourneyStore(applicationContext).use { it.getLocalService(id) }
        else -> null
    }

    private fun applyRoute(kind: String?, id: String?, route: Any?) {
        linked = route as? SeatJourneyImporter.LinkedRoute
        local = route as? SeatLocalService
        if (id != null && route == null) {
            routeKind = null
            routeId = null
            message(getString(R.string.seat_route_missing))
        } else {
            routeKind = kind
            routeId = id
        }
    }

    private fun openRoutePicker(kind: String) {
        val path = stagedPath ?: return
        if (!ready()) return
        val target = if (kind == ROUTE_TIMETABLE) SeatServicePickerActivity::class.java else SeatLocalServicesActivity::class.java
        val intent = Intent(this, target).putExtra(EXTRA_STAGED_PATH, path).putExtra(EXTRA_PICK, true)
        if (kind == ROUTE_TIMETABLE) servicePicker.launch(intent) else localPicker.launch(intent)
    }

    private fun selectRoute(kind: String, id: String) {
        runOperation({ loadRoute(kind, id) }) { route ->
            if (kind != routeKind || id != routeId) overrides.clear()
            applyRoute(kind, id, route)
            render()
        }
    }

    private fun visits(): List<SeatVisit>? = linked?.visits ?: local?.let {
        try {
            SeatImport.localVisits(it)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun routeText(): String {
        val visits = visits() ?: return getString(R.string.seat_route_none)
        val (label, name, type) = linked?.let { Triple(R.string.seat_route_timetable, it.name, it.busType) }
            ?: local!!.let { Triple(R.string.seat_route_local, it.name, it.busType) }
        val lines = mutableListOf(getString(label, name))
        type.takeIf { it.isNotBlank() }?.let { lines += it }
        lines += getString(R.string.seat_route_summary, visits.first().name, visits.last().name, visits.size)
        return lines.joinToString("\n")
    }

    // ---- Stops ----

    private fun renderStops(file: SeatBookingData): String? {
        binding.stopMappings.removeAllViews()
        val visits = visits()
        binding.stopsError.visibility = View.GONE
        if (visits == null) {
            binding.stopsIntro.setText(R.string.seat_stops_need_route)
            return getString(R.string.seat_route_required)
        }
        if (file.bookingStopNames.isEmpty()) {
            binding.stopsIntro.setText(R.string.seat_stops_whole_trip)
            return null
        }
        val mapping = SeatImport.stopMapping(file, visits, overrides)
        val unmatched = SeatImport.unmappedStops(file, mapping)
        binding.stopsIntro.text = if (unmatched.isEmpty()) getString(R.string.seat_stops_intro)
        else resources.getQuantityString(R.plurals.seat_stops_unmatched, unmatched.size, unmatched.size)
        file.bookingStopNames.forEach { name ->
            val row = ItemSeatStopMappingBinding.inflate(layoutInflater, binding.stopMappings, true)
            val mapped = mapping[SeatImport.key(name)]
            row.fileStopName.text = name
            row.mappedStop.text = mapped?.let { getString(R.string.seat_mapped_to, it) } ?: getString(R.string.seat_not_on_route)
            row.mappedStop.setTextColor(getColor(if (mapped == null) R.color.service_not_running else R.color.action_green))
            row.changeMapping.contentDescription = getString(R.string.seat_change_stop_for, name)
            row.changeMapping.setOnClickListener { chooseStop(name, visits) }
        }
        if (unmatched.isNotEmpty()) return binding.stopsIntro.text.toString()
        val misfits = SeatImport.misfits(file, visits, mapping)
        if (misfits.isEmpty()) return null
        val text = getString(R.string.seat_bookings_misfit, misfits.joinToString { "${it.bookingReference} (${it.seat})" })
        binding.stopsError.text = text
        binding.stopsError.visibility = View.VISIBLE
        return text
    }

    private fun chooseStop(fileName: String, visits: List<SeatVisit>) {
        if (!ready()) return
        val names = visits.map { it.name }.distinctBy(SeatImport::key)
        val labels = visits.withIndex().distinctBy { SeatImport.key(it.value.name) }.map { (index, visit) ->
            getString(R.string.seat_route_stop_choice, index + 1, visit.name)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.seat_match_stop_title, fileName))
            .setItems(labels.toTypedArray()) { _, which ->
                overrides[SeatImport.key(fileName)] = names[which]
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- Render and create ----

    private fun render() {
        val file = data ?: return
        binding.fileSummary.text = summary(file)
        binding.journeyDate.text = dateLabel(date)
        binding.journeyDate.contentDescription = getString(R.string.seat_journey_date_description, dateLabel(date))

        val totalProblem = totalProblem(file)
        val planProblem = if (totalProblem == null) planProblem(file) else null
        binding.totalSeatsLayout.error = totalProblem
        binding.planError.text = planProblem
        binding.planError.visibility = if (planProblem != null) View.VISIBLE else View.GONE
        val plan = layout
        binding.planName.text = plan?.let {
            getString(R.string.seat_plan_name_summary, planName ?: getString(R.string.seat_plan_custom),
                SeatPlans.seatCount(it), SeatPlans.rows(it))
        } ?: getString(R.string.seat_plan_none)
        if (plan != null) {
            binding.planPreview.visibility = View.VISIBLE
            SeatPlanGrid.render(binding.planPreview, plan, file.bookedSeats.toSet(), 28, null)
        } else {
            binding.planPreview.removeAllViews()
            binding.planPreview.visibility = View.GONE
        }

        binding.routeSummary.text = routeText()
        binding.linkService.setText(if (linked != null) R.string.seat_change_timetable else R.string.seat_link_timetable)
        binding.useLocalService.setText(if (local != null) R.string.seat_change_local_service else R.string.seat_use_local_service)
        renderStops(file)
        binding.createJourney.isEnabled = true
    }

    private fun problem(file: SeatBookingData): Pair<String, View>? {
        if (date?.let(SeatImport::validDate) != true) return getString(R.string.seat_choose_date) to binding.journeyDate
        seatProblem(file)?.let { return it to binding.totalSeatsLayout }
        renderStops(file)?.let { return it to binding.routeSummary }
        return null
    }

    private fun create() {
        val file = data ?: return
        if (!ready()) return
        problem(file)?.let { (text, view) ->
            binding.importScroll.smoothScrollTo(0, (view.parent as? View)?.top ?: view.top)
            message(text)
            return
        }
        val plan = layout ?: return
        val day = date ?: return
        val timetable = linked
        val service = local
        val choices = overrides.toMap()
        runOperation({
            when {
                timetable != null -> SeatJourneyImporter.createFromTimetable(applicationContext, file, timetable, choices, plan, day)
                service != null -> SeatJourneyImporter.createFromLocal(applicationContext, file, service, choices, plan, day)
                else -> throw IllegalArgumentException(getString(R.string.seat_route_required))
            }
        }, failure = { if (timetable != null) refresh() }) { stored ->
            setResult(RESULT_OK)
            startActivity(Intent(this, SeatJourneyActivity::class.java).putExtra(EXTRA_JOURNEY_ID, stored.id))
            finish()
        }
    }
}
