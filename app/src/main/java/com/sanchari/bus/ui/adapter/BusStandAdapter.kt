package com.sanchari.bus.ui.adapter

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.sanchari.bus.R
import com.sanchari.bus.data.manager.BusStandSchedule
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.BusStandEventKind
import com.sanchari.bus.databinding.ItemBusStandEventBinding
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import com.sanchari.bus.ui.helper.BusTypePresentation
import java.util.Locale

class BusStandAdapter(
    private val openService: (BusService) -> Unit,
    private val retry: () -> Unit
) : ListAdapter<BusStandAdapter.Row, RecyclerView.ViewHolder>(Diff) {
    sealed interface Row {
        data class Text(val key: String, val text: String, val heading: Boolean = false, val retry: Boolean = false) : Row
        data class Event(val upcoming: BusStandSchedule.Upcoming) : Row
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(oldItem: Row, newItem: Row): Boolean = when {
            oldItem is Row.Text && newItem is Row.Text -> oldItem.key == newItem.key
            oldItem is Row.Event && newItem is Row.Event ->
                oldItem.upcoming.event.identity == newItem.upcoming.event.identity
            else -> false
        }
        override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is Row.Event) 1 else 0

    private class TextHolder(val text: TextView) : RecyclerView.ViewHolder(text)
    private class EventHolder(val binding: ItemBusStandEventBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) EventHolder(ItemBusStandEventBinding.inflate(inflater, parent, false))
        else TextHolder(inflater.inflate(R.layout.item_bus_stand_text, parent, false) as TextView)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Text -> {
                val text = (holder as TextHolder).text
                text.text = row.text
                text.setTypeface(null, if (row.heading || row.retry) Typeface.BOLD else Typeface.NORMAL)
                text.setTextColor(if (row.heading || row.retry) ContextCompat.getColor(text.context, R.color.brand_primary)
                    else com.google.android.material.color.MaterialColors.getColor(text, android.R.attr.textColorPrimary))
                ViewCompat.setAccessibilityHeading(text, row.heading)
                text.setOnClickListener(if (row.retry) View.OnClickListener { retry() } else null)
                text.isClickable = row.retry
                text.isFocusable = row.retry
                text.minHeight = if (row.retry) (48 * text.resources.displayMetrics.density).toInt() else 0
            }
            is Row.Event -> {
                val binding = (holder as EventHolder).binding
                val upcoming = row.upcoming
                val event = upcoming.event
                val context = binding.root.context
                binding.serviceName.text = event.service.name
                binding.serviceIcon.setImageResource(BusTypePresentation.forType(event.service.type).icon)
                binding.serviceType.text = event.service.type
                binding.serviceType.isVisible = event.service.type.isNotBlank()
                binding.direction.text = context.getString(R.string.bus_stand_towards, event.endpointPlace)
                var time = TimetableTimeFormatter.format(
                    String.format(Locale.ROOT, "%02d:%02d", event.minute / 60, event.minute % 60))
                if (upcoming.tomorrow) time = context.getString(R.string.bus_stand_tomorrow, time)
                val relative = if (upcoming.minutesAway == 0) context.getString(R.string.bus_stand_now)
                    else context.getString(R.string.bus_stand_in_minutes, upcoming.minutesAway)
                binding.scheduledTime.text = context.getString(
                    if (event.kind == BusStandEventKind.DEPARTURE) R.string.bus_stand_scheduled_departure
                    else R.string.bus_stand_scheduled_arrival, time, relative)
                binding.root.setOnClickListener { openService(event.service) }
            }
        }
    }
}
