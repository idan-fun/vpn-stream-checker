package com.streamchecker.vpn.ui

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.streamchecker.vpn.R
import com.streamchecker.vpn.databinding.ItemLocationResultBinding
import com.streamchecker.vpn.model.LocationTestResult
import com.streamchecker.vpn.model.TestStatus
import com.streamchecker.vpn.model.VpnServer

class ResultsAdapter(
    private val onReconnectClick: (VpnServer) -> Unit,
    private val onTraceClick: (LocationTestResult) -> Unit,
    private val onItemClick: (LocationTestResult) -> Unit = {}
) : ListAdapter<LocationTestResult, ResultsAdapter.Holder>(Diff) {

    object Diff : DiffUtil.ItemCallback<LocationTestResult>() {
        override fun areItemsTheSame(oldItem: LocationTestResult, newItem: LocationTestResult): Boolean =
            oldItem.location.equals(newItem.location, ignoreCase = true)

        override fun areContentsTheSame(oldItem: LocationTestResult, newItem: LocationTestResult): Boolean =
            oldItem == newItem
    }

    inner class Holder(private val binding: ItemLocationResultBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: LocationTestResult) {
            val ctx = binding.root.context
            val flag = GeoLocationLookup.resolveCountryFlag(item.server, item.location)
            val baseName = item.server?.displayName() ?: item.location
            binding.tvLocationName.text = if (flag.isNotBlank()) "$flag $baseName" else baseName

            val (badgeText, badgeColorRes, strokeColorRes) = when (item.status) {
                TestStatus.PASS -> Triple("WORKING", R.color.status_pass, R.color.status_pass)
                TestStatus.PLAYLIST_ONLY_OK -> Triple("STREAM ERR", R.color.status_warn, R.color.status_warn)
                TestStatus.FAIL -> Triple("BLOCKED / FAIL", R.color.status_fail, R.color.divider)
                TestStatus.VPN_ERROR -> Triple("VPN ERROR", R.color.status_fail, R.color.divider)
                TestStatus.CONNECTING_VPN -> Triple("CONNECTING", R.color.status_testing, R.color.status_testing)
                TestStatus.TESTING_STREAM -> Triple("TESTING", R.color.status_testing, R.color.status_testing)
                TestStatus.PENDING -> Triple("QUEUED", R.color.status_queued, R.color.divider)
                TestStatus.SKIPPED -> Triple("SKIPPED", R.color.status_idle, R.color.divider)
            }

            binding.root.strokeColor = ContextCompat.getColor(ctx, strokeColorRes)
            binding.tvStatusBadge.text = badgeText
            binding.tvStatusBadge.background = GradientDrawable().apply {
                cornerRadius = 18f
                setColor(ContextCompat.getColor(ctx, badgeColorRes))
            }

            if (item.status == TestStatus.PASS && item.check != null) {
                val tier = WorkingComparisonHelper.classifyQualityTier(item.check.streamSpeedKbps)
                QualityBadgeStyler.bind(binding.tvQualityBadge, tier)
            } else {
                binding.tvQualityBadge.visibility = View.GONE
            }

            val loadPart = item.server?.let { srv ->
                if (srv.load > 0) "Load: ${srv.load}%" else null
            }
            val metaParts = buildList {
                item.exitIp?.let { add("Exit IP: ${it.shortLabel()}") }
                loadPart?.let { add(it) }
            }
            if (metaParts.isNotEmpty()) {
                binding.tvExitIp.visibility = View.VISIBLE
                binding.tvExitIp.text = metaParts.joinToString("  •  ")
            } else {
                binding.tvExitIp.visibility = View.GONE
            }

            binding.tvDetails.text = formatDetails(item)

            val server = item.server
            val canReconnect = item.status == TestStatus.PASS && server != null
            binding.btnReconnect.visibility = if (canReconnect) View.VISIBLE else View.GONE
            binding.btnReconnect.setOnClickListener {
                if (server != null) onReconnectClick(server)
            }

            val hasTrace = !item.check?.diagnosticTrace.isNullOrBlank()
            binding.btnDetailsTrace.visibility = if (hasTrace) View.VISIBLE else View.GONE
            binding.btnDetailsTrace.setOnClickListener { onTraceClick(item) }

            binding.root.setOnClickListener { onItemClick(item) }
        }

        private fun formatDetails(item: LocationTestResult): String {
            val check = item.check
            if (check == null) {
                return item.note ?: when (item.status) {
                    TestStatus.PENDING -> "Waiting in queue"
                    TestStatus.CONNECTING_VPN -> "Connecting WireGuard tunnel..."
                    TestStatus.TESTING_STREAM -> "Testing playlist & probing live video stream..."
                    else -> "No details"
                }
            }

            val lines = mutableListOf<String>()
            check.xtreamInfo?.let { x ->
                if (x.activeCons != null && x.maxConnections != null) {
                    lines.add("Account: ${x.status ?: "Active"} • Connections: ${x.activeCons}/${x.maxConnections}")
                }
            }

            if (check.playlistOk) {
                lines.add("Playlist: OK (${check.channelsFound} ch sampled, ${check.playlistLatencyMs}ms)")
            } else {
                lines.add("Playlist: FAIL — ${check.playlistError ?: "Unknown error"}")
            }

            if (check.streamOk) {
                val kbRead = check.streamBytesRead / 1024
                val chName = check.testedChannelName?.take(40) ?: "Sample channel"
                val uaShort = check.usedUserAgent?.substringBefore(' ')?.take(20) ?: ""
                lines.add(
                    "Stream: OK [$chName] — ${check.streamFormatDetected}, ${kbRead}KB, " +
                        "${check.streamTtfbMs}ms TTFB, ${check.streamSpeedKbps} kbps" +
                        if (uaShort.isNotBlank()) " ($uaShort)" else ""
                )
            } else if (check.playlistOk) {
                val chName = check.testedChannelName?.take(40) ?: "Sample channel"
                lines.add("Stream: FAIL [$chName] — ${check.streamError ?: "Unknown error"}")
            }

            return lines.joinToString("\n")
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val binding = ItemLocationResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Holder(binding)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.bind(getItem(position))
    }
}
