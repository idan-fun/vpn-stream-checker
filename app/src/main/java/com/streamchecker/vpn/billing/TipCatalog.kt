package com.streamchecker.vpn.billing

/**
 * Configuration and URL helpers for optional peer-to-peer "Buy Me a Tea" tips via PayPal.Me.
 * 100% voluntary, zero locked features, opens externally in the user's browser.
 */
data class TipOption(
    val id: String,
    val emoji: String,
    val title: String,
    val subtitle: String,
    val amountLabel: String,
    val url: String
)

object TipCatalog {
    const val PAYPAL_HANDLE = "IdanDrinksTea"
    const val PAYPAL_BASE_URL = "https://paypal.me/$PAYPAL_HANDLE"

    fun buildPayPalUrl(amount: Int? = null): String {
        return if (amount != null && amount > 0) {
            "$PAYPAL_BASE_URL/$amount"
        } else {
            PAYPAL_BASE_URL
        }
    }

    val options: List<TipOption> = listOf(
        TipOption(
            id = "tip_tea_small",
            emoji = "\uD83C\uDF75",
            title = "Cup of Tea",
            subtitle = "A quick warm brew",
            amountLabel = "$3",
            url = buildPayPalUrl(3)
        ),
        TipOption(
            id = "tip_tea_medium",
            emoji = "\uD83E\uDED6",
            title = "Pot of Tea",
            subtitle = "Helps keep VPN catalogs updated",
            amountLabel = "$5",
            url = buildPayPalUrl(5)
        ),
        TipOption(
            id = "tip_tea_large",
            emoji = "\uD83D\uDECD\uFE0F",
            title = "Loose-Leaf Tea Tin",
            subtitle = "Supports future updates & features",
            amountLabel = "$10",
            url = buildPayPalUrl(10)
        ),
        TipOption(
            id = "tip_tea_custom",
            emoji = "\u2728",
            title = "Custom Amount",
            subtitle = "Choose any amount on PayPal.Me",
            amountLabel = "Open",
            url = buildPayPalUrl(null)
        )
    )
}
