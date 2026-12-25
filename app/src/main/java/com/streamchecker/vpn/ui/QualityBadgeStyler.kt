package com.streamchecker.vpn.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * Styles compact streaming bitrate readiness pills (4K, FHD, HD, SD) consistently
 * across TV working tiles, Phone comparison rows, and Phone result cards.
 */
object QualityBadgeStyler {

    fun bind(badgeView: TextView, tier: StreamQualityTier) {
        if (tier == StreamQualityTier.UNKNOWN || tier.badge.isBlank()) {
            badgeView.visibility = View.GONE
            return
        }
        val dp = badgeView.resources.displayMetrics.density
        val (bgHex, strokeHex, textHex) = when (tier) {
            StreamQualityTier.UHD_4K -> Triple("#0E3444", "#22D3EE", "#67E8F9")
            StreamQualityTier.FHD_1080P -> Triple("#103425", "#34D399", "#6EE7B7")
            StreamQualityTier.HD_720P -> Triple("#261E40", "#A78BFA", "#DDD6FE")
            StreamQualityTier.SD -> Triple("#332510", "#FBBF24", "#FDE68A")
            StreamQualityTier.UNKNOWN -> Triple("#182028", "#2B3642", "#8B949E")
        }
        badgeView.visibility = View.VISIBLE
        badgeView.text = tier.badge
        badgeView.setTextColor(Color.parseColor(textHex))
        badgeView.background = GradientDrawable().apply {
            cornerRadius = 6f * dp
            setColor(Color.parseColor(bgHex))
            setStroke((1f * dp).toInt().coerceAtLeast(1), Color.parseColor(strokeHex))
        }
    }
}
