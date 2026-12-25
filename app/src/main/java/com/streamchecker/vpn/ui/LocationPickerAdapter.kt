package com.streamchecker.vpn.ui

import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.streamchecker.vpn.R
import com.streamchecker.vpn.model.VpnServer
import com.streamchecker.vpn.vpn.VpnServerCatalog

enum class LocationRegionFilter {
    ALL,
    LAST_WORKED,
    ONE_PER_COUNTRY,
    EUROPE,
    ME_AFRICA,
    AMERICAS,
    ASIA_PACIFIC
}

/**
 * Pure filtering & selection controller for the locations picker (also unit-testable on JVM).
 */
class LocationPickerFilterState(
    private val allServers: List<VpnServer>,
    val selectedIds: MutableSet<String>,
    lastWorkedIds: Set<String> = emptySet(),
    private val catalog: VpnServerCatalog = VpnServerCatalog()
) {
    private val lastWorkedIdsLower: Set<String> = lastWorkedIds.map { it.lowercase() }.toSet()

    var regionFilter: LocationRegionFilter = LocationRegionFilter.ALL
        private set

    var searchQuery: String = ""
        private set

    var visibleServers: List<VpnServer> = allServers
        private set

    fun isLastWorked(serverId: String): Boolean = lastWorkedIdsLower.contains(serverId.lowercase())

    fun lastWorkedMatchCount(): Int = allServers.count { isLastWorked(it.id) }

    fun setRegion(filter: LocationRegionFilter, replaceSelectionWithMatches: Boolean): List<VpnServer> {
        regionFilter = filter
        recomputeVisible()
        if (replaceSelectionWithMatches) {
            selectedIds.clear()
            visibleServers.forEach { selectedIds.add(it.id) }
        }
        return visibleServers
    }

    fun setSearch(query: String): List<VpnServer> {
        searchQuery = query
        recomputeVisible()
        return visibleServers
    }

    /** Selects ONLY the currently visible (region + search filtered) locations. */
    fun selectOnlyVisible() {
        selectedIds.clear()
        visibleServers.forEach { selectedIds.add(it.id) }
    }

    /** Adds all currently visible locations to the existing selection. */
    fun addVisibleToSelection() {
        visibleServers.forEach { selectedIds.add(it.id) }
    }

    /** Clears ALL selections across the entire vendor list. */
    fun clearAllSelection() {
        selectedIds.clear()
    }

    private fun recomputeVisible() {
        val regionFiltered = when (regionFilter) {
            LocationRegionFilter.ALL -> allServers
            LocationRegionFilter.LAST_WORKED -> allServers.filter { isLastWorked(it.id) }
            LocationRegionFilter.ONE_PER_COUNTRY -> catalog.oneServerPerCountry(allServers)
            LocationRegionFilter.EUROPE -> allServers.filter { it.region.contains("Europe", ignoreCase = true) }
            LocationRegionFilter.ME_AFRICA -> allServers.filter {
                it.region.contains("Middle East", ignoreCase = true) ||
                    it.region.contains("Africa", ignoreCase = true)
            }
            LocationRegionFilter.AMERICAS -> allServers.filter { it.region.contains("America", ignoreCase = true) }
            LocationRegionFilter.ASIA_PACIFIC -> allServers.filter { it.region.contains("Asia", ignoreCase = true) }
        }

        val q = searchQuery.trim().lowercase()
        visibleServers = if (q.isEmpty()) {
            regionFiltered
        } else {
            regionFiltered.filter {
                it.country.lowercase().contains(q) ||
                    it.city.lowercase().contains(q) ||
                    it.region.lowercase().contains(q) ||
                    it.endpointHost.lowercase().contains(q) ||
                    it.id.lowercase().contains(q)
            }
        }
    }
}

class LocationPickerAdapter(
    allServers: List<VpnServer>,
    selectedIds: MutableSet<String>,
    lastWorkedIds: Set<String> = emptySet(),
    private val onSelectionChanged: () -> Unit
) : RecyclerView.Adapter<LocationPickerAdapter.Holder>() {

    val filterState = LocationPickerFilterState(allServers, selectedIds, lastWorkedIds)

    fun setRegionFilter(filter: LocationRegionFilter, replaceSelectionWithMatches: Boolean = true) {
        filterState.setRegion(filter, replaceSelectionWithMatches)
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun filter(query: String) {
        filterState.setSearch(query)
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun selectOnlyVisible() {
        filterState.selectOnlyVisible()
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun addVisibleToSelection() {
        filterState.addVisibleToSelection()
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun clearAllSelection() {
        filterState.clearAllSelection()
        notifyDataSetChanged()
        onSelectionChanged()
    }

    fun visibleCount(): Int = filterState.visibleServers.size

    inner class Holder(
        val root: LinearLayout,
        val checkBox: CheckBox,
        val title: TextView,
        val subtitle: TextView
    ) : RecyclerView.ViewHolder(root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val dp = ctx.resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val cb = CheckBox(ctx)
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (6 * dp).toInt()
            }
        }

        val title = TextView(ctx).apply {
            textSize = 14f
            setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
        }
        val subtitle = TextView(ctx).apply {
            textSize = 11f
            setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
        }
        textCol.addView(title)
        textCol.addView(subtitle)
        row.addView(cb)
        row.addView(textCol)
        return Holder(row, cb, title, subtitle)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val server = filterState.visibleServers[position]
        holder.title.text = server.displayName()
        holder.subtitle.text = buildString {
            if (server.region.isNotBlank()) append(server.region).append(" • ")
            append(server.endpointHost.substringBefore(".prod."))
            if (server.load > 0) append(" • load ${server.load}%")
            if (filterState.isLastWorked(server.id)) append(" • ✓ Last worked")
        }

        holder.checkBox.setOnCheckedChangeListener(null)
        holder.checkBox.isChecked = filterState.selectedIds.contains(server.id)

        val toggle = {
            if (filterState.selectedIds.contains(server.id)) {
                filterState.selectedIds.remove(server.id)
                holder.checkBox.isChecked = false
            } else {
                filterState.selectedIds.add(server.id)
                holder.checkBox.isChecked = true
            }
            onSelectionChanged()
        }
        holder.root.setOnClickListener { toggle() }
        holder.checkBox.setOnClickListener {
            if (holder.checkBox.isChecked) filterState.selectedIds.add(server.id)
            else filterState.selectedIds.remove(server.id)
            onSelectionChanged()
        }
    }

    override fun getItemCount(): Int = filterState.visibleServers.size
}
