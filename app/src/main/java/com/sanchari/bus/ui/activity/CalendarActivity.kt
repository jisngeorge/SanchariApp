package com.sanchari.bus.ui.activity

import android.content.Intent
import android.database.sqlite.SQLiteException
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sanchari.bus.BuildConfig
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.RecordsFormat
import com.sanchari.bus.data.manager.CalendarReminders
import com.sanchari.bus.data.manager.RecordTemplates
import com.sanchari.bus.data.model.CalendarDate
import com.sanchari.bus.data.model.CalendarRecord
import com.sanchari.bus.data.model.RecordTypes
import com.sanchari.bus.data.model.RecordsDocument
import com.sanchari.bus.databinding.ActivityCalendarBinding
import com.sanchari.bus.databinding.ItemCalendarDayBinding
import com.sanchari.bus.databinding.ItemCalendarRecordBinding
import com.sanchari.bus.ui.helper.AppNavigation
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.DateFormat
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Month calendar of user-owned records (diary notes now; maintenance, revenue and
 * payments later). Repeating entries are expanded for the visible month only.
 */
class CalendarActivity : RecordsBaseActivity() {
    private companion object {
        const val STATE_MONTH = "calendar_month"
        const val STATE_SELECTED = "calendar_selected"
        const val MAX_DOTS = 3
    }

    private data class MonthData(
        val byDate: Map<CalendarDate, List<CalendarRecord>>,
        val vehicles: Map<String, String>,
        val templates: List<CalendarRecord> = emptyList(),
        val reminderWarning: Int? = null
    )

    private lateinit var binding: ActivityCalendarBinding
    private lateinit var month: CalendarDate
    private lateinit var selected: CalendarDate
    private var data = MonthData(emptyMap(), emptyMap())
    private var loadJob: Job? = null
    private val adapter = DayAdapter()

    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) export(uri)
    }

    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readImport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCalendarBinding.inflate(layoutInflater)
        AppNavigation.install(this, binding.root, binding.toolbar)
        binding.toolbar.inflateMenu(R.menu.menu_calendar)
        binding.toolbar.overflowIcon = binding.toolbar.overflowIcon?.mutate()?.apply { setTint(Color.WHITE) }
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_records_import -> {
                    if (ready()) importer.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                    true
                }
                R.id.action_records_export -> {
                    if (ready()) exporter.launch("sanchari-records-${CalendarDate.today()}.json")
                    true
                }
                else -> false
            }
        }

        val today = CalendarDate.today()
        selected = (savedInstanceState?.getString(STATE_SELECTED) ?: intent.getStringExtra(EXTRA_DATE))
            ?.let(CalendarDate::parse) ?: today
        month = (savedInstanceState?.getString(STATE_MONTH)?.let(CalendarDate::parse) ?: selected).firstOfMonth()

        buildWeekdayRow()
        ViewCompat.setAccessibilityHeading(binding.monthTitle, true)
        ViewCompat.setAccessibilityHeading(binding.selectedDate, true)
        binding.monthGrid.layoutManager = GridLayoutManager(this, 7)
        binding.monthGrid.adapter = adapter
        binding.monthGrid.itemAnimator = null
        binding.previousMonth.setOnClickListener { showMonth(month.plusMonths(-1), keepDay = true) }
        binding.nextMonth.setOnClickListener { showMonth(month.plusMonths(1), keepDay = true) }
        binding.todayButton.setOnClickListener {
            val now = CalendarDate.today()
            selected = now
            showMonth(now.firstOfMonth(), keepDay = false)
        }
        binding.addNote.setOnClickListener {
            if (ready()) {
                startActivity(Intent(this, DiaryEditorActivity::class.java).putExtra(EXTRA_DATE, selected.toString()))
            }
        }
        binding.templates.setOnClickListener { showTemplates() }
        binding.reminderAccess.setOnClickListener {
            if (data.reminderWarning == R.string.calendar_reminder_untimed) message(getString(R.string.calendar_reminder_untimed))
            else ensureReminderAccess({ load() })
        }
        renderMonth()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    override fun onStop() {
        loadJob?.cancel()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_MONTH, month.toString())
        outState.putString(STATE_SELECTED, selected.toString())
    }

    private fun showMonth(target: CalendarDate, keepDay: Boolean) {
        val first = target.firstOfMonth()
        if (first.year !in CalendarDate.MIN_YEAR..CalendarDate.MAX_YEAR) return
        month = first
        if (keepDay) {
            val day = minOf(selected.day, CalendarDate.daysInMonth(first.year, first.month))
            selected = CalendarDate(first.year, first.month, day)
        }
        data = data.copy(byDate = emptyMap())
        renderMonth()
        load()
    }

    private fun load() {
        loadJob?.cancel()
        val from = month.firstOfMonth()
        val to = month.lastOfMonth()
        loadJob = lifecycleScope.launch {
            try {
                val result = readStore { store ->
                    val records = store.exportDocument(System.currentTimeMillis()).records
                    val reminders = records.filter { !it.deleted && it.type != RecordTypes.DIARY_TEMPLATE && it.reminder != null }
                    val active = CalendarReminders.reconcile(applicationContext, store)
                    val warning = when {
                        reminders.isNotEmpty() && !active -> R.string.calendar_reminders_blocked
                        reminders.any { it.time == null && it.reminder?.time == null } -> R.string.calendar_reminder_untimed
                        else -> null
                    }
                    MonthData(
                        store.calendarEntries(from, to).groupBy { it.date },
                        store.subjects().associate { it.id to it.label }, store.templates(), warning
                    )
                }
                if (from != month.firstOfMonth()) return@launch
                data = result
                renderMonth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SQLiteException) {
                message(getString(R.string.calendar_error))
            } catch (e: IllegalArgumentException) {
                message(getString(R.string.calendar_error))
            }
        }
    }

    private fun buildWeekdayRow() {
        val names = DateFormatSymbols.getInstance().shortWeekdays
        val first = Calendar.getInstance().firstDayOfWeek
        binding.weekdays.removeAllViews()
        repeat(7) { offset ->
            val day = (first - 1 + offset) % 7 + 1
            binding.weekdays.addView(TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                gravity = android.view.Gravity.CENTER
                text = names[day]
                setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Caption)
                setTypeface(typeface, Typeface.BOLD)
            })
        }
    }

    private fun renderMonth() {
        val title = SimpleDateFormat("LLLL yyyy", Locale.getDefault()).format(toCalendar(month).time)
        binding.monthTitle.text = title
        binding.reminderAccess.visibility = if (data.reminderWarning == null) View.GONE else View.VISIBLE
        data.reminderWarning?.let { binding.reminderAccess.setText(it) }
        val firstDayOfWeek = Calendar.getInstance().firstDayOfWeek - 1
        val leading = Math.floorMod(month.dayOfWeek() - firstDayOfWeek, 7)
        val days = CalendarDate.daysInMonth(month.year, month.month)
        val cells = ArrayList<CalendarDate?>()
        repeat(leading) { cells.add(null) }
        for (day in 1..days) cells.add(CalendarDate(month.year, month.month, day))
        while (cells.size % 7 != 0) cells.add(null)
        adapter.submit(cells)
        renderDay()
    }

    private fun renderDay() {
        val today = CalendarDate.today()
        val dateText = formatDate(selected)
        binding.selectedDate.text = if (selected == today) getString(R.string.calendar_day_today, dateText) else dateText
        binding.dayEntries.removeAllViews()
        val entries = entriesFor(selected)
        binding.emptyDay.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        entries.forEach { record ->
            val item = ItemCalendarRecordBinding.inflate(layoutInflater, binding.dayEntries, false)
            val color = recordColor(record)
            item.recordStripe.setBackgroundColor(color)
            item.recordType.text = if (record.type == RecordTypes.DIARY || record.color != null) getString(
                R.string.calendar_record_color, typeLabel(record.type),
                resources.getStringArray(R.array.diary_colors)[RecordTemplates.colorIndex(record)]
            ) else typeLabel(record.type)
            item.recordType.setTextColor(color)
            item.recordTitle.text = displayTitle(record)
            val meta = metaLine(record)
            item.recordMeta.text = meta
            item.recordMeta.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
            val notes = if (record.title.isBlank()) "" else record.notes
            item.recordNotes.text = notes
            item.recordNotes.visibility = if (notes.isBlank()) View.GONE else View.VISIBLE
            item.root.setOnClickListener { open(record) }
            binding.dayEntries.addView(item.root)
        }
    }

    private fun entriesFor(date: CalendarDate): List<CalendarRecord> =
        data.byDate[date].orEmpty().sortedWith(compareBy<CalendarRecord>({ it.time ?: "" }, { displayTitle(it) }, { it.id }))

    private fun displayTitle(record: CalendarRecord): String = record.title.ifBlank {
        record.notes.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(80)
            ?: getString(R.string.calendar_untitled)
    }

    private fun metaLine(record: CalendarRecord): String = listOfNotNull(
        record.time?.let(TimetableTimeFormatter::format) ?: getString(R.string.calendar_record_all_day),
        record.recurrence?.let { getString(R.string.calendar_record_repeats) },
        record.subjectId?.let(data.vehicles::get)?.let { getString(R.string.calendar_record_vehicle, it) },
        record.tags.takeIf { it.isNotEmpty() }?.joinToString(", ") { "#$it" }
    ).joinToString(" · ")

    private fun open(record: CalendarRecord) {
        if (!ready()) return
        if (record.type == RecordTypes.DIARY) {
            startActivity(Intent(this, DiaryEditorActivity::class.java)
                .putExtra(EXTRA_RECORD_ID, record.id).putExtra(EXTRA_DATE, selected.toString()))
            return
        }
        val text = listOf(
            displayTitle(record),
            metaLine(record),
            record.notes,
            record.data.takeIf { it.isNotEmpty() }?.entries?.joinToString("\n") { (key, value) -> "$key: $value" }.orEmpty(),
            getString(R.string.calendar_record_read_only)
        ).filter { it.isNotBlank() }.joinToString("\n\n")
        AlertDialog.Builder(this).setTitle(typeLabel(record.type)).setView(selectableText(text))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun showTemplates() {
        if (!ready()) return
        val templates = data.templates
        AlertDialog.Builder(this).setTitle(R.string.calendar_templates)
            .setItems(templates.map(::displayTitle).toTypedArray()) { _, index ->
                startActivity(Intent(this, DiaryEditorActivity::class.java).putExtra(EXTRA_RECORD_ID, templates[index].id))
            }
            .setPositiveButton(R.string.diary_template_new) { _, _ ->
                startActivity(Intent(this, DiaryEditorActivity::class.java)
                    .putExtra(EXTRA_TEMPLATE, true).putExtra(EXTRA_DATE, selected.toString()))
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun select(date: CalendarDate) {
        val previous = selected
        selected = date
        adapter.refresh(previous)
        adapter.refresh(date)
        renderDay()
    }

    private fun export(uri: Uri) {
        runOperation({ store ->
            val text = RecordsFormat.serialize(store.exportDocument(System.currentTimeMillis()), BuildConfig.VERSION_CODE)
            val stream = contentResolver.openOutputStream(uri, "wt") ?: throw IOException(getString(R.string.calendar_file_error))
            stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }) { message(getString(R.string.calendar_export_done)) }
    }

    private fun readImport(uri: Uri) {
        runOperation({ store ->
            val stream = contentResolver.openInputStream(uri) ?: throw IOException(getString(R.string.calendar_file_error))
            val bytes = stream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    if (output.size() > RecordsFormat.MAX_BYTES) {
                        throw IllegalArgumentException(getString(R.string.calendar_file_too_large))
                    }
                }
                output.toByteArray()
            }
            val document = try {
                RecordsFormat.parse(bytes)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException(getString(R.string.calendar_import_invalid, e.message.orEmpty()))
            }
            document to store.preview(document)
        }) { (document, summary) ->
            if (summary.changes == 0) {
                message(getString(R.string.calendar_import_nothing))
                return@runOperation
            }
            AlertDialog.Builder(this).setTitle(R.string.calendar_import_preview_title)
                .setMessage(getString(
                    R.string.calendar_import_preview, summary.added, summary.updated, summary.deleted,
                    summary.unchanged, summary.subjectsAdded, summary.subjectsUpdated
                ))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.calendar_import_apply) { _, _ -> applyImport(document) }
                .show()
        }
    }

    private fun applyImport(document: RecordsDocument) {
        runOperation({ store -> store.import(document) }) { summary ->
            message(getString(R.string.calendar_import_done, summary.changes))
            load()
        }
    }

    private fun selectableText(text: String): View {
        val padding = (24 * resources.displayMetrics.density).toInt()
        return ScrollView(this).apply {
            addView(TextView(this@CalendarActivity).apply {
                this.text = text
                setTextIsSelectable(true)
                setPadding(padding, padding / 2, padding, 0)
                setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Body2)
            })
        }
    }

    private inner class DayAdapter : RecyclerView.Adapter<DayAdapter.Holder>() {
        private var cells = emptyList<CalendarDate?>()

        inner class Holder(val item: ItemCalendarDayBinding) : RecyclerView.ViewHolder(item.root)

        fun submit(values: List<CalendarDate?>) {
            cells = values
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        fun refresh(date: CalendarDate) {
            val index = cells.indexOf(date)
            if (index >= 0) notifyItemChanged(index)
        }

        override fun getItemCount() = cells.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemCalendarDayBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = holder.item
            val date = cells[position]
            item.dayDots.removeAllViews()
            if (date == null) {
                item.dayNumber.text = ""
                item.dayNumber.background = null
                item.root.isClickable = false
                item.root.isFocusable = false
                item.root.contentDescription = null
                item.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                item.root.setOnClickListener(null)
                return
            }
            val today = CalendarDate.today()
            val entries = data.byDate[date].orEmpty()
            item.dayNumber.text = String.format(Locale.getDefault(), "%d", date.day)
            item.dayNumber.background = when (date) {
                selected -> ContextCompat.getDrawable(this@CalendarActivity, R.drawable.calendar_day_selected)
                today -> ContextCompat.getDrawable(this@CalendarActivity, R.drawable.calendar_day_today)
                else -> null
            }
            item.dayNumber.setTypeface(null, if (date == today || date == selected) Typeface.BOLD else Typeface.NORMAL)
            val size = (6 * resources.displayMetrics.density).toInt()
            val margin = (2 * resources.displayMetrics.density).toInt()
            entries.sortedBy { it.id }.map(::recordColor).distinct().take(MAX_DOTS).forEach { color ->
                item.dayDots.addView(View(this@CalendarActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(size, size).apply { setMargins(margin, 0, margin, 0) }
                    background = ContextCompat.getDrawable(this@CalendarActivity, R.drawable.calendar_dot)?.mutate()
                        ?.apply { setTint(color) }
                })
            }
            val label = formatDate(date, DateFormat.LONG).let { if (date == today) getString(R.string.calendar_day_today, it) else it }
            item.root.contentDescription = if (entries.isEmpty()) getString(R.string.calendar_day_description_empty, label)
            else getString(R.string.calendar_day_description, label, entries.size)
            item.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            item.root.isClickable = true
            item.root.isFocusable = true
            item.root.isSelected = date == selected
            item.root.setOnClickListener { select(date) }
        }

    }
}
