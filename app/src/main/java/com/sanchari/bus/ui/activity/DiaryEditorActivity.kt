package com.sanchari.bus.ui.activity

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.RecordsFormat
import com.sanchari.bus.data.manager.RecordTemplates
import com.sanchari.bus.data.manager.CalendarReminders
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.Recurrence
import com.sanchari.bus.data.model.RecurrenceFrequency
import com.sanchari.bus.data.model.SubjectKinds
import com.sanchari.bus.data.model.Reminder
import com.sanchari.bus.databinding.ActivityDiaryEditorBinding
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import java.text.DateFormat
import java.util.UUID
import kotlinx.coroutines.launch

/** Daily notes are independent snapshots; template saves only fill previously missing dates. */
class DiaryEditorActivity : RecordsBaseActivity() {
    private companion object {
        const val STATE_ORIGINAL = "diary_original"
        const val STATE_INITIAL = "diary_initial"
        const val STATE_DATE = "diary_date"
        const val STATE_TIME = "diary_time"
        const val STATE_UNTIL = "diary_until"
        const val STATE_REPEAT = "diary_repeat"
        const val STATE_INITIAL_VEHICLE = "diary_initial_vehicle"
        const val STATE_COLOR = "diary_color"
        const val STATE_REMINDER_TIME = "diary_reminder_time"
        const val STATE_REMINDER_ENABLED = "diary_reminder_enabled"
        const val STATE_TEMPLATE = "diary_template"
        const val STATE_NEW_ID = "diary_new_id"

        /** Repeat choices by index; null means no repeat, the last optional entry keeps an imported rule. */
        val FREQUENCIES = listOf(
            null, RecurrenceFrequency.DAILY, RecurrenceFrequency.WEEKLY,
            RecurrenceFrequency.MONTHLY, RecurrenceFrequency.YEARLY
        )
        const val CUSTOM = 5
    }

    private lateinit var binding: ActivityDiaryEditorBinding
    private var original: CalendarRecord? = null
    private var date: CalendarDate = CalendarDate.today()
    private var time: String? = null
    private var until: CalendarDate? = null
    private var repeat = 0
    private var initial: String? = null
    private var initialVehicle = ""
    private var loaded = false
    private var color = 0
    private var colorChosen = false
    private var reminderTime: String? = null
    private var templateMode = false
    private var newRecordId = UUID.randomUUID().toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDiaryEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_diary_delete) {
                confirmDelete()
                true
            } else false
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        binding.dateButton.setOnClickListener { pickDate() }
        binding.timeButton.setOnClickListener { pickTime() }
        binding.clearTime.setOnClickListener {
            time = null
            renderPickers()
        }
        binding.untilButton.setOnClickListener { pickUntil() }
        binding.clearUntil.setOnClickListener {
            until = null
            renderPickers()
        }
        binding.repeatInput.setOnItemClickListener { _, _, position, _ ->
            repeat = position
            renderPickers()
        }
        binding.reminderEnabled.setOnCheckedChangeListener { _, _ -> renderPickers() }
        binding.reminderTimeButton.setOnClickListener {
            if (time == null) {
                val (hour, minute) = reminderTime?.split(":")?.map(String::toInt) ?: listOf(9, 0)
                TimePickerDialog(this, { _, h, m ->
                    reminderTime = "%02d:%02d".format(java.util.Locale.ROOT, h, m)
                    renderPickers()
                }, hour, minute, false).show()
            } else pickTime()
        }
        binding.colorInput.setAdapter(ArrayAdapter(
            this, android.R.layout.simple_list_item_1, resources.getStringArray(R.array.diary_colors)
        ))
        binding.colorInput.setOnItemClickListener { _, _, position, _ ->
            color = position
            colorChosen = true
            renderColor()
        }
        binding.saveNote.setOnClickListener { save() }

        val recordId = intent.getStringExtra(EXTRA_RECORD_ID)
        newRecordId = savedInstanceState?.getString(STATE_NEW_ID) ?: newRecordId
        templateMode = intent.getBooleanExtra(EXTRA_TEMPLATE, false)
        if (templateMode) repeat = 1
        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_INITIAL)) {
            original = savedInstanceState.getString(STATE_ORIGINAL)?.let(RecordsFormat::recordFromString)
            initial = savedInstanceState.getString(STATE_INITIAL)
            initialVehicle = savedInstanceState.getString(STATE_INITIAL_VEHICLE).orEmpty()
            date = savedInstanceState.getString(STATE_DATE)?.let(CalendarDate::parse) ?: date
            time = savedInstanceState.getString(STATE_TIME)
            until = savedInstanceState.getString(STATE_UNTIL)?.let(CalendarDate::parse)
            repeat = savedInstanceState.getInt(STATE_REPEAT)
            color = savedInstanceState.getInt(STATE_COLOR)
            colorChosen = true
            reminderTime = savedInstanceState.getString(STATE_REMINDER_TIME)
            templateMode = savedInstanceState.getBoolean(STATE_TEMPLATE)
            binding.reminderEnabled.isChecked = savedInstanceState.getBoolean(STATE_REMINDER_ENABLED, true)
            showEditor()
        } else if (recordId != null) {
            runOperation({ store -> store.getRecord(recordId)?.takeIf { !it.deleted }?.let { record ->
                record to record.subjectId?.let { id -> store.subjects().firstOrNull { it.id == id }?.label }.orEmpty()
            } ?: throw IllegalArgumentException(getString(R.string.diary_missing)) }, failure = { finish() }) { (record, vehicle) ->
                val occurrence = intent.getStringExtra(EXTRA_DATE)?.let(CalendarDate::parse) ?: record.date
                original = if (record.type == RecordTypes.DIARY && record.recurrence != null) record.copy(
                    id = RecordsFormat.generatedId("day", record.id, occurrence.toString()),
                    date = occurrence, recurrence = null, templateId = record.id, templateDate = occurrence
                ) else record
                templateMode = record.type == RecordTypes.DIARY_TEMPLATE
                date = original!!.date
                time = record.time
                until = original!!.recurrence?.until
                repeat = repeatIndex(original!!.recurrence)
                color = RecordTemplates.colorIndex(record)
                reminderTime = record.reminder?.time
                binding.reminderEnabled.isChecked = record.reminder != null
                binding.titleInput.setText(record.title)
                binding.notesInput.setText(record.notes)
                binding.tagsInput.setText(record.tags.joinToString(", "))
                binding.vehicleInput.setText(vehicle, false)
                initialVehicle = vehicle
                showEditor()
                initial = snapshot()
            }
        } else {
            intent.getStringExtra(EXTRA_DATE)?.let(CalendarDate::parse)?.let { date = it }
            showEditor()
            initial = snapshot()
        }
        loadVehicles(assignColor = savedInstanceState == null && recordId == null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!loaded) return
        original?.let { outState.putString(STATE_ORIGINAL, RecordsFormat.recordToString(it)) }
        outState.putString(STATE_INITIAL, initial)
        outState.putString(STATE_INITIAL_VEHICLE, initialVehicle)
        outState.putString(STATE_DATE, date.toString())
        outState.putString(STATE_TIME, time)
        outState.putString(STATE_UNTIL, until?.toString())
        outState.putInt(STATE_REPEAT, repeat)
        outState.putInt(STATE_COLOR, color)
        outState.putString(STATE_REMINDER_TIME, reminderTime)
        outState.putBoolean(STATE_REMINDER_ENABLED, binding.reminderEnabled.isChecked)
        outState.putBoolean(STATE_TEMPLATE, templateMode)
        outState.putString(STATE_NEW_ID, newRecordId)
    }

    private fun showEditor() {
        loaded = true
        val editing = original != null
        binding.toolbar.setTitle(when {
            templateMode -> if (editing) R.string.diary_template_edit else R.string.diary_template_new
            editing -> R.string.diary_edit_title
            else -> R.string.diary_new_title
        })
        binding.toolbar.menu.clear()
        if (editing) binding.toolbar.inflateMenu(R.menu.menu_diary_editor)
        binding.repeatNotice.visibility = if (templateMode || original?.templateId != null) View.VISIBLE else View.GONE
        binding.repeatNotice.setText(if (templateMode) R.string.diary_template_edit_help else R.string.diary_series_notice)
        binding.saveNote.setText(if (templateMode) R.string.diary_template_save else R.string.diary_save)
        val labels = mutableListOf(
            getString(R.string.diary_repeat_none), getString(R.string.diary_repeat_daily),
            getString(R.string.diary_repeat_weekly), getString(R.string.diary_repeat_monthly),
            getString(R.string.diary_repeat_yearly)
        )
        if (original?.recurrence?.let { repeatIndex(it) == CUSTOM } == true) labels.add(getString(R.string.diary_repeat_custom))
        if (repeat >= labels.size) repeat = 0
        binding.repeatInput.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, labels))
        binding.repeatInput.setText(labels[repeat], false)
        binding.repeatInput.isEnabled = original == null || templateMode
        val repeatVisibility = if (original == null || templateMode) View.VISIBLE else View.GONE
        binding.repeatHeading.visibility = repeatVisibility
        binding.templateHelp.visibility = repeatVisibility
        binding.repeatCard.visibility = repeatVisibility
        binding.diaryContent.visibility = View.VISIBLE
        renderPickers()
    }

    private fun loadVehicles(assignColor: Boolean) {
        lifecycleScope.launch {
            val (labels, nextColor) = try {
                readStore { store ->
                    val counts = IntArray(RecordTemplates.COLOR_COUNT)
                    store.exportDocument(System.currentTimeMillis()).records
                        .filter { !it.deleted }.distinctBy { it.templateId ?: it.id }
                        .forEach { counts[RecordTemplates.colorIndex(it)]++ }
                    store.subjects().filter { it.kind == SubjectKinds.VEHICLE }.map { it.label } to
                        counts.indices.minBy { counts[it] }
                }
            } catch (e: SQLiteException) {
                message(getString(R.string.calendar_error))
                return@launch
            } catch (e: IllegalArgumentException) {
                message(getString(R.string.calendar_error))
                return@launch
            }
            binding.vehicleInput.setAdapter(ArrayAdapter(this@DiaryEditorActivity, android.R.layout.simple_list_item_1, labels))
            if (assignColor && !colorChosen) {
                val wasDirty = dirty()
                color = nextColor
                renderColor()
                if (!wasDirty) initial = snapshot()
            }
        }
    }

    private fun renderColor() {
        binding.colorInput.setText(resources.getStringArray(R.array.diary_colors)[color], false)
        binding.colorInput.setTextColor(ContextCompat.getColor(this, RECORD_COLORS[color]))
    }

    private fun renderPickers() {
        renderColor()
        binding.dateButton.text = getString(R.string.diary_date, formatDate(date))
        binding.timeButton.text = time?.let { getString(R.string.diary_time, TimetableTimeFormatter.format(it)) }
            ?: getString(R.string.diary_no_time)
        binding.clearTime.visibility = if (time == null) View.GONE else View.VISIBLE
        binding.untilRow.visibility = if (repeat != 0) View.VISIBLE else View.GONE
        binding.untilButton.text = until?.let { getString(R.string.diary_until, formatDate(it, DateFormat.MEDIUM)) }
            ?: getString(R.string.diary_no_until)
        binding.clearUntil.visibility = if (until == null) View.GONE else View.VISIBLE
        binding.reminderTimeButton.visibility = if (binding.reminderEnabled.isChecked) View.VISIBLE else View.GONE
        binding.reminderTimeButton.text = when {
            time != null -> getString(R.string.diary_reminder_note_time, TimetableTimeFormatter.format(time!!))
            reminderTime != null -> getString(R.string.diary_reminder_at, TimetableTimeFormatter.format(reminderTime!!))
            else -> getString(R.string.diary_reminder_time)
        }
        val offset = original?.reminder?.minutesBefore ?: 0
        if (offset > 0 && (time != null || reminderTime != null)) {
            binding.reminderTimeButton.text = getString(
                R.string.diary_reminder_before, offset, TimetableTimeFormatter.format(time ?: reminderTime!!)
            )
        }
    }

    private fun pickDate() {
        DatePickerDialog(this, { _, year, month, day ->
            date = CalendarDate(year, month + 1, day)
            renderPickers()
        }, date.year, date.month - 1, date.day).show()
    }

    private fun pickUntil() {
        val start = until ?: date
        DatePickerDialog(this, { _, year, month, day ->
            until = CalendarDate(year, month + 1, day)
            renderPickers()
        }, start.year, start.month - 1, start.day).apply {
            datePicker.minDate = toCalendar(date).timeInMillis
        }.show()
    }

    private fun pickTime() {
        val (hour, minute) = time?.split(":")?.map(String::toInt) ?: listOf(9, 0)
        TimePickerDialog(this, { _, h, m ->
            time = "%02d:%02d".format(java.util.Locale.ROOT, h, m)
            renderPickers()
        }, hour, minute, false).show()
    }

    private fun repeatIndex(recurrence: Recurrence?): Int = when {
        recurrence == null -> 0
        recurrence.interval != 1 || recurrence.count != null -> CUSTOM
        else -> FREQUENCIES.indexOf(recurrence.frequency)
    }

    private fun tags(): List<String> = binding.tagsInput.text?.toString().orEmpty()
        .split(',').map(String::trim).filter(String::isNotEmpty).distinct()

    private fun snapshot(): String = listOf(
        date.toString(), time.orEmpty(), binding.titleInput.text?.toString().orEmpty().trim(),
        binding.notesInput.text?.toString().orEmpty().trimEnd(), tags().joinToString(","),
        binding.vehicleInput.text?.toString().orEmpty().trim(), repeat.toString(), until?.toString().orEmpty(),
        color.toString(), binding.reminderEnabled.isChecked.toString(), reminderTime.orEmpty()
    ).joinToString("\u0000")

    private fun dirty() = loaded && initial != null && snapshot() != initial

    private fun buildRecord(now: Long): CalendarRecord {
        val title = binding.titleInput.text?.toString().orEmpty().trim()
        val notes = binding.notesInput.text?.toString().orEmpty().trimEnd()
        require(title.isNotEmpty() || notes.isNotBlank()) { getString(R.string.diary_empty) }
        require(!templateMode || repeat != 0) { getString(R.string.diary_template_repeat_required) }
        val recurrence = when (repeat) {
            0 -> null
            CUSTOM -> original?.recurrence?.copy(until = until).also {
                require(until != null && until!! >= date) { getString(R.string.diary_until_required) }
            }
            else -> {
                val end = until
                require(end != null) { getString(R.string.diary_until_required) }
                require(end >= date) { getString(R.string.diary_until_before_date) }
                Recurrence(FREQUENCIES[repeat]!!, until = end)
            }
        }
        val base = original
        val reminder = if (binding.reminderEnabled.isChecked) {
            require(time != null || reminderTime != null) { getString(R.string.diary_reminder_time_required) }
            Reminder(base?.reminder?.minutesBefore ?: 0, reminderTime)
        } else null
        val type = if (recurrence != null) RecordTypes.DIARY_TEMPLATE else RecordTypes.DIARY
        val record = base?.copy(
            type = type, date = date, time = time, title = title, notes = notes, tags = tags(),
            recurrence = recurrence, reminder = reminder, color = color, updatedAt = maxOf(now, base.updatedAt + 1)
        ) ?: CalendarRecord(
            id = newRecordId, type = type, date = date, time = time,
            title = title, notes = notes, tags = tags(), recurrence = recurrence, reminder = reminder,
            color = color, createdAt = now, updatedAt = now
        )
        // Applies the same limits as imported files (lengths, tag count, recurrence).
        RecordsFormat.decodeRecord(RecordsFormat.encodeRecord(record), getString(R.string.diary_new_title))
        return record
    }

    private fun save(accessChecked: Boolean = false) {
        if (!loaded || !ready()) return
        val now = System.currentTimeMillis()
        val record = try {
            buildRecord(now)
        } catch (e: IllegalArgumentException) {
            message(e.message ?: getString(R.string.calendar_error))
            return
        }
        if (record.reminder != null && !accessChecked && !CalendarReminders.available(this)) {
            ensureReminderAccess({ save(accessChecked = true) }, {
                binding.reminderEnabled.isChecked = false
                save(accessChecked = true)
            })
            return
        }
        val vehicle = binding.vehicleInput.text?.toString().orEmpty().trim()
        val keepSubject = vehicle == initialVehicle.trim()
        runOperation({ store ->
            store.saveDiary(record, if (keepSubject) null else vehicle, now)
            CalendarReminders.cancelNotification(applicationContext, record.id)
        }) {
            Toast.makeText(this, if (record.type == RecordTypes.DIARY_TEMPLATE) R.string.toast_diary_template_saved else R.string.diary_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun confirmDelete() {
        val id = original?.id ?: return
        if (!ready()) return
        AlertDialog.Builder(this)
            .setTitle(if (templateMode) R.string.diary_template_delete_title else R.string.diary_delete_title)
            .setMessage(if (templateMode) R.string.diary_template_delete_message else R.string.diary_delete_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.diary_delete_confirm) { _, _ ->
                runOperation({ store ->
                    val now = System.currentTimeMillis()
                    if (store.getRecord(id) == null) original?.let { store.saveRecord(it) }
                    check(store.deleteRecord(id, now))
                    CalendarReminders.cancelNotification(applicationContext, id)
                }) {
                    Toast.makeText(this, R.string.diary_deleted, Toast.LENGTH_SHORT).show()
                    finish()
                }
            }.show()
    }

    private fun leave() {
        if (busy) return
        if (!dirty()) {
            finish()
            return
        }
        AlertDialog.Builder(this).setTitle(R.string.diary_discard_title).setMessage(R.string.diary_discard_message)
            .setNegativeButton(R.string.diary_keep_editing, null)
            .setPositiveButton(R.string.diary_discard) { _, _ -> finish() }
            .show()
    }
}
