package com.streamchecker.vpn.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.streamchecker.vpn.R

/**
 * Applies crisp, modern 10-foot TV D-pad focus highlights (luminous cyan/ice-white ring,
 * subtle fill lift, soft elevation, and gentle scale animation) so the selected button or
 * location card is unmistakable from across the room while keeping the dark UI sleek.
 */
object TvFocusStyler {

    private val FOCUS_RING_WHITE = Color.parseColor("#F0F6FC")
    private val FOCUS_RING_CYAN = Color.parseColor("#7CF4F4")
    private val FOCUSED_SLATE_FILL = Color.parseColor("#23394D")
    private val FOCUSED_TEAL_FILL = Color.parseColor("#2CE0E0")

    fun styleHeaderIcon(view: View) {
        val dp = view.resources.displayMetrics.density
        view.setBackgroundResource(R.drawable.bg_tv_icon_focus)
        view.setOnFocusChangeListener { v, hasFocus ->
            animateScale(v, if (hasFocus) 1.12f else 1.0f, if (hasFocus) 6f * dp else 0f)
        }
    }

    fun styleSummaryRow(view: View) {
        val dp = view.resources.displayMetrics.density
        view.setBackgroundResource(R.drawable.bg_tv_row_focus)
        view.setOnFocusChangeListener { v, hasFocus ->
            animateScale(v, if (hasFocus) 1.015f else 1.0f, if (hasFocus) 4f * dp else 0f)
        }
    }

    fun styleActionButton(
        button: MaterialButton,
        isPrimaryFilled: Boolean,
        restingStrokeColor: Int,
        restingFillColor: Int,
        restingTextColor: Int,
        focusedFillColor: Int? = null
    ) {
        val dp = button.resources.displayMetrics.density
        val activeFocusFill = focusedFillColor ?: if (isPrimaryFilled) FOCUSED_TEAL_FILL else FOCUSED_SLATE_FILL
        fun apply(hasFocus: Boolean) {
            if (hasFocus) {
                button.strokeWidth = (2.5f * dp).toInt()
                button.strokeColor = ColorStateList.valueOf(if (isPrimaryFilled) FOCUS_RING_WHITE else FOCUS_RING_CYAN)
                button.backgroundTintList = ColorStateList.valueOf(activeFocusFill)
                button.setTextColor(if (isPrimaryFilled) restingTextColor else FOCUS_RING_WHITE)
                animateScale(button, 1.06f, 8f * dp)
            } else {
                button.strokeWidth = if (isPrimaryFilled) 0 else (1.2f * dp).toInt()
                button.strokeColor = ColorStateList.valueOf(restingStrokeColor)
                button.backgroundTintList = ColorStateList.valueOf(restingFillColor)
                button.setTextColor(restingTextColor)
                animateScale(button, 1.0f, 0f)
            }
        }
        apply(button.isFocused)
        button.setOnFocusChangeListener { _, hasFocus -> apply(hasFocus) }
    }

    fun styleToggleButton(button: MaterialButton, active: Boolean) {
        button.setTag(R.id.tag_tv_toggle_active, active)
        applyToggleVisual(button, active, button.isFocused)

        if (button.getTag(R.id.tag_tv_focus_bound) != true) {
            button.setTag(R.id.tag_tv_focus_bound, true)
            button.setOnFocusChangeListener { v, hasFocus ->
                val btn = v as MaterialButton
                val isActive = (btn.getTag(R.id.tag_tv_toggle_active) as? Boolean) == true
                applyToggleVisual(btn, isActive, hasFocus)
            }
        }
    }

    private fun applyToggleVisual(button: MaterialButton, active: Boolean, hasFocus: Boolean) {
        val ctx = button.context
        val dp = ctx.resources.displayMetrics.density
        val teal = ContextCompat.getColor(ctx, R.color.surfshark_teal)
        val darkBg = ContextCompat.getColor(ctx, R.color.surface_dark)
        val bgText = ContextCompat.getColor(ctx, R.color.bg_dark)
        val primaryText = ContextCompat.getColor(ctx, R.color.text_primary)
        val divider = ContextCompat.getColor(ctx, R.color.divider)

        when {
            active && hasFocus -> {
                button.backgroundTintList = ColorStateList.valueOf(FOCUSED_TEAL_FILL)
                button.setTextColor(bgText)
                button.strokeColor = ColorStateList.valueOf(FOCUS_RING_WHITE)
                button.strokeWidth = (2.5f * dp).toInt()
                animateScale(button, 1.07f, 8f * dp)
            }
            active -> {
                button.backgroundTintList = ColorStateList.valueOf(teal)
                button.setTextColor(bgText)
                button.strokeColor = ColorStateList.valueOf(teal)
                button.strokeWidth = (1f * dp).toInt()
                animateScale(button, 1.0f, 0f)
            }
            hasFocus -> {
                button.backgroundTintList = ColorStateList.valueOf(FOCUSED_SLATE_FILL)
                button.setTextColor(FOCUS_RING_WHITE)
                button.strokeColor = ColorStateList.valueOf(FOCUS_RING_CYAN)
                button.strokeWidth = (2.5f * dp).toInt()
                animateScale(button, 1.07f, 8f * dp)
            }
            else -> {
                button.backgroundTintList = ColorStateList.valueOf(darkBg)
                button.setTextColor(primaryText)
                button.strokeColor = ColorStateList.valueOf(divider)
                button.strokeWidth = (1f * dp).toInt()
                animateScale(button, 1.0f, 0f)
            }
        }
    }

    fun styleCardItem(
        card: MaterialCardView,
        baseBgColor: Int,
        baseStrokeColor: Int,
        focusedBgColor: Int,
        focusedStrokeColor: Int = FOCUS_RING_CYAN,
        onFocusChanged: ((Boolean) -> Unit)? = null
    ) {
        val dp = card.resources.displayMetrics.density
        fun apply(hasFocus: Boolean) {
            if (hasFocus) {
                card.setCardBackgroundColor(focusedBgColor)
                card.strokeColor = focusedStrokeColor
                card.strokeWidth = (2.5f * dp).toInt()
                card.cardElevation = 6f * dp
                animateScale(card, 1.025f, 4f * dp)
            } else {
                card.setCardBackgroundColor(baseBgColor)
                card.strokeColor = baseStrokeColor
                card.strokeWidth = (1f * dp).toInt()
                card.cardElevation = 0f
                animateScale(card, 1.0f, 0f)
            }
        }
        apply(card.isFocused)
        card.setOnFocusChangeListener { _, hasFocus ->
            apply(hasFocus)
            onFocusChanged?.invoke(hasFocus)
        }
    }

    private fun animateScale(view: View, scale: Float, translationZ: Float) {
        view.animate()
            .scaleX(scale)
            .scaleY(scale)
            .translationZ(translationZ)
            .setDuration(110L)
            .start()
    }
}
