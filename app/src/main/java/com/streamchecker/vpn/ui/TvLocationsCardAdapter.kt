package com.streamchecker.vpn.ui

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.streamchecker.vpn.R
import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import java.util.Locale

sealed class TvLocationCardEntry {
    abstract val id: String

    data class Working(
        override val id: String,
        val pinId: String,
        val row: WorkingComparisonRow,
        val result: LocationTestResult,
        val maxLatencyMs: Long
    ) : TvLocationCardEntry()

    data object Divider : TvLocationCardEntry() {
        override val id: String = "__divider__"
    }

    data class Pill(
        override val id: String,
        val pinId: String,
        val result: LocationTestResult
    ) : TvLocationCardEntry()
}

/**
 * Bounded, D-pad navigable 2-column RecyclerView adapter for the TV Locations + Metrics card.
 * Both working locations (with Latency, Speed & Load bars) and remaining locations (flag+city pills)
 * render two per row (span = 1), separated by a subtle full-width non-focusable divider when both exist.
 */
class TvLocationsCardAdapter(
    private val onItemClick: (LocationTestResult) -> Unit,
    private val onItemFocusChanged: (pinId: String?, hasFocus: Boolean) -> Unit
) : ListAdapter<TvLocationCardEntry, RecyclerView.ViewHolder>(Diff) {

    object Diff : DiffUtil.ItemCallback<TvLocationCardEntry>() {
        override fun areItemsTheSame(oldItem: TvLocationCardEntry, newItem: TvLocationCardEntry): Boolean =
            oldItem::class == newItem::class && oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: TvLocationCardEntry, newItem: TvLocationCardEntry): Boolean =
            oldItem == newItem
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is TvLocationCardEntry.Working -> VIEW_TYPE_WORKING
        is TvLocationCardEntry.Divider -> VIEW_TYPE_DIVIDER
        is TvLocationCardEntry.Pill -> VIEW_TYPE_PILL
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_WORKING -> WorkingHolder(
                inflater.inflate(R.layout.item_tv_working_bar, parent, false)
            )
            VIEW_TYPE_DIVIDER -> DividerHolder(
                inflater.inflate(R.layout.item_tv_section_divider, parent, false)
            )
            else -> PillHolder(
                inflater.inflate(R.layout.item_tv_location_pill, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = getItem(position)) {
            is TvLocationCardEntry.Working -> (holder as WorkingHolder).bind(entry)
            is TvLocationCardEntry.Divider -> Unit
            is TvLocationCardEntry.Pill -> (holder as PillHolder).bind(entry)
        }
    }

    class DividerHolder(itemView: View) : RecyclerView.ViewHolder(itemView)

    inner class WorkingHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val card: MaterialCardView = itemView as MaterialCardView
        private val tvFlagCity: TextView = itemView.findViewById(R.id.tvTvWorkFlagCity)
        private val tvQualityBadge: TextView = itemView.findViewById(R.id.tvTvWorkQualityBadge)
        private val barLatency: LinearProgressIndicator = itemView.findViewById(R.id.barTvWorkLatency)
        private val tvLatencyVal: TextView = itemView.findViewById(R.id.tvTvWorkLatencyVal)
        private val barSpeed: LinearProgressIndicator = itemView.findViewById(R.id.barTvWorkSpeed)
        private val tvSpeedVal: TextView = itemView.findViewById(R.id.tvTvWorkSpeedVal)
        private val barLoad: LinearProgressIndicator = itemView.findViewById(R.id.barTvWorkLoad)
        private val tvLoadVal: TextView = itemView.findViewById(R.id.tvTvWorkLoadVal)

        fun bind(entry: TvLocationCardEntry.Working) {
            val row = entry.row
            val result = entry.result
            tvFlagCity.text = GeoLocationLookup.formatFlagAndCity(result.server, result.location)
            QualityBadgeStyler.bind(tvQualityBadge, row.qualityTier)

            val safeMaxLat = entry.maxLatencyMs.coerceAtLeast(1L).toDouble()
            barLatency.progress = ((row.latencyMs.toDouble() / safeMaxLat) * 100.0).toInt().coerceIn(8, 100)
            val latColor = when {
                row.latencyScorePercent >= 75 -> Color.parseColor("#34D399")
                row.latencyScorePercent >= 45 -> Color.parseColor("#FBBF24")
                else -> Color.parseColor("#FB7185")
            }
            barLatency.setIndicatorColor(latColor)
            tvLatencyVal.text = "${row.latencyMs}ms"

            barSpeed.progress = row.speedPercentOfMax.coerceIn(6, 100)
            tvSpeedVal.text = if (row.speedKbps >= 1000) {
                String.format(Locale.US, "%.1fM", row.speedKbps / 1000.0)
            } else {
                "${row.speedKbps}k"
            }

            val loadPct = row.serverLoadPercent
            if (loadPct != null) {
                barLoad.progress = loadPct.coerceIn(5, 100)
                val loadColor = when {
                    loadPct <= 40 -> Color.parseColor("#A78BFA")
                    loadPct <= 75 -> Color.parseColor("#F59E0B")
                    else -> Color.parseColor("#F85149")
                }
                barLoad.setIndicatorColor(loadColor)
                tvLoadVal.text = "$loadPct%"
            } else {
                barLoad.progress = 0
                tvLoadVal.text = "--"
            }

            TvFocusStyler.styleCardItem(
                card = card,
                baseBgColor = Color.parseColor("#11251D"),
                baseStrokeColor = Color.parseColor("#2EA043"),
                focusedBgColor = Color.parseColor("#1B3C2F"),
                focusedStrokeColor = Color.parseColor("#7CF4F4"),
                onFocusChanged = { hasFocus -> onItemFocusChanged(entry.pinId, hasFocus) }
            )
            card.setOnClickListener { onItemClick(result) }
        }
    }

    inner class PillHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val card: MaterialCardView = itemView as MaterialCardView
        private val tvLabel: TextView = itemView.findViewById(R.id.tvTvPillFlagCity)

        fun bind(entry: TvLocationCardEntry.Pill) {
            val item = entry.result
            tvLabel.text = GeoLocationLookup.formatFlagAndCity(item.server, item.location)

            val (bgHex, focusedBgHex, strokeHex, textHex) = when (item.status) {
                TestStatus.CONNECTING_VPN, TestStatus.TESTING_STREAM ->
                    Quad("#2A2110", "#3F3116", "#FBBF24", "#FEF3C7")
                TestStatus.PLAYLIST_ONLY_OK ->
                    Quad("#262012", "#3B311B", "#D29922", "#FDE68A")
                TestStatus.FAIL, TestStatus.VPN_ERROR ->
                    Quad("#241417", "#3A1F25", "#F85149", "#FCA5A5")
                else ->
                    Quad("#121D2C", "#1E324B", "#3B82F6", "#BFDBFE")
            }

            tvLabel.setTextColor(Color.parseColor(textHex))
            TvFocusStyler.styleCardItem(
                card = card,
                baseBgColor = Color.parseColor(bgHex),
                baseStrokeColor = Color.parseColor(strokeHex),
                focusedBgColor = Color.parseColor(focusedBgHex),
                focusedStrokeColor = Color.parseColor("#7CF4F4"),
                onFocusChanged = { hasFocus -> onItemFocusChanged(entry.pinId, hasFocus) }
            )
            card.setOnClickListener { onItemClick(item) }
        }
    }

    private data class Quad(val bg: String, val focusedBg: String, val stroke: String, val text: String)

    companion object {
        const val VIEW_TYPE_WORKING = 1
        const val VIEW_TYPE_PILL = 2
        const val VIEW_TYPE_DIVIDER = 3
    }
}
