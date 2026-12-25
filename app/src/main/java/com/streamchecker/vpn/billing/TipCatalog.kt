package com.streamchecker.vpn.billing

/**
 * Pure-Kotlin catalog and formatting helpers for Google Play Billing consumable tips.
 * Create matching one-time in-app products in Google Play Console under Monetize -> Products -> In-app products.
 */
data class TipTierSpec(
    val productId: String,
    val emoji: String,
    val defaultTitle: String,
    val subtitle: String,
    val suggestedUsdHint: String
)

data class TipTierDisplay(
    val spec: TipTierSpec,
    val title: String,
    val formattedPrice: String?,
    val isAvailable: Boolean
)

object TipCatalog {
    const val PRODUCT_TIP_SMALL = "tip_coffee_small"
    const val PRODUCT_TIP_MEDIUM = "tip_coffee_medium"
    const val PRODUCT_TIP_LARGE = "tip_coffee_large"

    // Standard BillingClient.BillingResponseCode values mirrored here for JVM unit tests
    private const val CODE_SERVICE_TIMEOUT = -3
    private const val CODE_FEATURE_NOT_SUPPORTED = -2
    private const val CODE_SERVICE_DISCONNECTED = -1
    private const val CODE_OK = 0
    private const val CODE_USER_CANCELED = 1
    private const val CODE_SERVICE_UNAVAILABLE = 2
    private const val CODE_BILLING_UNAVAILABLE = 3
    private const val CODE_ITEM_UNAVAILABLE = 4
    private const val CODE_DEVELOPER_ERROR = 5
    private const val CODE_ERROR = 6
    private const val CODE_ITEM_ALREADY_OWNED = 7
    private const val CODE_NETWORK_ERROR = 12

    val tiers: List<TipTierSpec> = listOf(
        TipTierSpec(
            productId = PRODUCT_TIP_SMALL,
            emoji = "\u2615",
            defaultTitle = "Small Coffee",
            subtitle = "A quick espresso boost",
            suggestedUsdHint = "$1.99"
        ),
        TipTierSpec(
            productId = PRODUCT_TIP_MEDIUM,
            emoji = "\u2615\u2615",
            defaultTitle = "Double Espresso",
            subtitle = "Helps keep VPN catalogs up to date",
            suggestedUsdHint = "$4.99"
        ),
        TipTierSpec(
            productId = PRODUCT_TIP_LARGE,
            emoji = "\uD83D\uDECD\uFE0F",
            defaultTitle = "Bag of Coffee Beans",
            subtitle = "Supports future updates & features",
            suggestedUsdHint = "$9.99"
        )
    )

    val productIds: List<String> = tiers.map { it.productId }

    fun findByProductId(productId: String): TipTierSpec? =
        tiers.firstOrNull { it.productId == productId }

    fun isKnownTipProduct(productId: String): Boolean =
        findByProductId(productId) != null

    fun buildTierRows(
        availablePrices: Map<String, String>,
        customTitles: Map<String, String> = emptyMap()
    ): List<TipTierDisplay> {
        return tiers.map { spec ->
            val price = availablePrices[spec.productId]?.takeIf { it.isNotBlank() }
            val resolvedTitle = customTitles[spec.productId]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: spec.defaultTitle
            TipTierDisplay(
                spec = spec,
                title = resolvedTitle,
                formattedPrice = price,
                isAvailable = price != null
            )
        }
    }

    fun formatFriendlyBillingError(responseCode: Int, debugMessage: String? = null): String {
        return when (responseCode) {
            CODE_OK -> ""
            CODE_USER_CANCELED -> "Purchase canceled."
            CODE_BILLING_UNAVAILABLE, CODE_FEATURE_NOT_SUPPORTED ->
                "Google Play Billing is unavailable on this device. Install from Google Play to send in-app tips."
            CODE_ITEM_UNAVAILABLE ->
                "Tip options are not active on Google Play yet."
            CODE_SERVICE_UNAVAILABLE, CODE_SERVICE_DISCONNECTED, CODE_SERVICE_TIMEOUT, CODE_NETWORK_ERROR ->
                "Could not reach Google Play right now. Check your connection and tap Retry."
            CODE_ITEM_ALREADY_OWNED ->
                "Finalizing a previous coffee tip — please try again in a moment."
            CODE_DEVELOPER_ERROR, CODE_ERROR -> {
                val detail = debugMessage?.trim().orEmpty()
                if (detail.isNotEmpty()) {
                    "Google Play Billing error ($responseCode): $detail"
                } else {
                    "Google Play Billing returned an error ($responseCode). Please try again later."
                }
            }
            else -> "Google Play Billing error ($responseCode). Please try again later."
        }
    }
}
