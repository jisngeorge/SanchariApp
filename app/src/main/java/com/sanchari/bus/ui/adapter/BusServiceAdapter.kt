package com.sanchari.bus.ui.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.content.ContextCompat
import androidx.appcompat.widget.TooltipCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import com.sanchari.bus.data.model.RouteSearchResult
import com.sanchari.bus.data.model.BusService
import com.sanchari.bus.data.model.RouteSearchStatistics
import com.sanchari.bus.R
import com.sanchari.bus.databinding.ItemBusServiceBinding
import com.sanchari.bus.ui.helper.TimetableTimeFormatter
import com.sanchari.bus.ui.helper.BusTypePresentation

class BusServiceAdapter(
    private val showEndpoints: Boolean = false,
    private val onItemClick: (BusService) -> Unit
) : ListAdapter<RouteSearchResult, BusServiceAdapter.BusServiceViewHolder>(ServiceDiff) {
    private var slowResults: Set<RouteSearchResult> = emptySet()
    private var precomputedList: List<RouteSearchResult>? = null
    private var precomputedStatistics: RouteSearchStatistics? = null
    private object WarningChanged

    fun submitResults(
        results: List<RouteSearchResult>,
        statistics: RouteSearchStatistics?,
        commitCallback: Runnable? = null
    ) {
        precomputedList = results
        precomputedStatistics = statistics
        submitList(results, commitCallback)
    }

    override fun onCurrentListChanged(
        previousList: List<RouteSearchResult>,
        currentList: List<RouteSearchResult>
    ) {
        val updated = when {
            showEndpoints -> null
            precomputedList === currentList -> precomputedStatistics
            else -> RouteSearchStatistics.fromResults(currentList)
        }
        precomputedList = null
        precomputedStatistics = null
        val previousSlow = slowResults
        slowResults = if (updated == null) emptySet() else {
            currentList.filterTo(HashSet()) { it.service.isRunning && updated.isSlow(it.service) }
        }
        if (previousList.isNotEmpty()) {
            currentList.forEachIndexed { index, result ->
                if ((result in previousSlow) != (result in slowResults)) {
                    // Filtering can change a warning without changing the route result itself.
                    notifyItemChanged(index, WarningChanged)
                }
            }
        }
        super.onCurrentListChanged(previousList, currentList)
    }

    private object ServiceDiff : DiffUtil.ItemCallback<RouteSearchResult>() {
        override fun areItemsTheSame(oldItem: RouteSearchResult, newItem: RouteSearchResult): Boolean =
            oldItem.service.serviceId == newItem.service.serviceId &&
                oldItem.fromRouteStopId == newItem.fromRouteStopId && oldItem.toRouteStopId == newItem.toRouteStopId

        override fun areContentsTheSame(oldItem: RouteSearchResult, newItem: RouteSearchResult): Boolean =
            oldItem == newItem
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BusServiceViewHolder {
        val binding = ItemBusServiceBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        binding.fromPlace.isVisible = showEndpoints
        binding.toPlace.isVisible = showEndpoints
        if (showEndpoints) {
            binding.root.orientation = LinearLayout.VERTICAL
            binding.serviceHeader.updateLayoutParams<LinearLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                weight = 0f
            }
            binding.endpointTimes.updateLayoutParams<LinearLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
            }
        } else {
            binding.endpointTimes.updateLayoutParams<LinearLayout.LayoutParams> {
                topMargin = 0
            }
        }
        return BusServiceViewHolder(binding)
    }

    override fun onBindViewHolder(holder: BusServiceViewHolder, position: Int) {
        val service = getItem(position)
        holder.bind(service)
    }

    override fun onBindViewHolder(
        holder: BusServiceViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isNotEmpty() && payloads.all { it === WarningChanged }) {
            holder.bindWarning(getItem(position))
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class BusServiceViewHolder(private val binding: ItemBusServiceBinding) :
        RecyclerView.ViewHolder(binding.root) {

        // Store default text color to restore it for recycled views
        private val defaultTextColor = binding.serviceName.currentTextColor

        fun bind(result: RouteSearchResult) {
            val service = result.service
            val context = binding.root.context

            binding.serviceName.text = service.name

            binding.fromTime.text = TimetableTimeFormatter.format(service.fromTime)
            binding.toTime.text = TimetableTimeFormatter.format(service.toTime)
            binding.fromPlace.text = context.getString(R.string.result_from_place, result.fromPlace)
            binding.toPlace.text = context.getString(R.string.result_to_place, result.toPlace)

            binding.root.alpha = 1.0f // Reset alpha in case view is recycled

            bindWarning(result)

            val appearance = BusTypePresentation.forType(service.type)
            binding.serviceIcon.setImageResource(appearance.icon)
            binding.serviceType.text = context.getString(appearance.label)

            // Set the click listener for the whole item
            binding.root.setOnClickListener {
                onItemClick(service)
            }
        }

        fun bindWarning(result: RouteSearchResult) {
            val service = result.service
            val context = binding.root.context
            val isSlow = result in slowResults
            val warning = when {
                !service.isRunning -> context.getString(R.string.service_not_running_warning)
                isSlow -> context.getString(R.string.service_slow_warning)
                else -> null
            }
            binding.serviceName.setTextColor(when {
                !service.isRunning -> ContextCompat.getColor(context, R.color.service_not_running)
                isSlow -> ContextCompat.getColor(context, R.color.service_slow)
                else -> defaultTextColor
            })
            binding.serviceName.contentDescription = warning?.let { "${service.name}. $it" }
            TooltipCompat.setTooltipText(binding.serviceName, warning)
        }
    }
}