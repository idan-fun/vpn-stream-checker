package com.streamchecker.vpn

import com.streamchecker.vpn.billing.TipCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TipCatalogTest {

    @Test
    fun canonicalProductIdsAndOrderAreStable() {
        assertEquals(
            listOf(
                TipCatalog.PRODUCT_TIP_SMALL,
                TipCatalog.PRODUCT_TIP_MEDIUM,
                TipCatalog.PRODUCT_TIP_LARGE
            ),
            TipCatalog.productIds
        )
        assertTrue(TipCatalog.isKnownTipProduct("tip_coffee_small"))
        assertTrue(TipCatalog.isKnownTipProduct("tip_coffee_medium"))
        assertTrue(TipCatalog.isKnownTipProduct("tip_coffee_large"))
        assertFalse(TipCatalog.isKnownTipProduct("unknown_sku"))
        assertNotNull(TipCatalog.findByProductId("tip_coffee_medium"))
        assertNull(TipCatalog.findByProductId("unknown_sku"))
    }

    @Test
    fun buildTierRowsMapsPricesAndCustomTitlesPreservingOrder() {
        val rows = TipCatalog.buildTierRows(
            availablePrices = mapOf(
                TipCatalog.PRODUCT_TIP_LARGE to "₪34.90",
                TipCatalog.PRODUCT_TIP_SMALL to "₪6.90"
            ),
            customTitles = mapOf(
                TipCatalog.PRODUCT_TIP_SMALL to "Espresso Shot"
            )
        )

        assertEquals(3, rows.size)

        // Small Coffee: available with custom Play title
        assertEquals(TipCatalog.PRODUCT_TIP_SMALL, rows[0].spec.productId)
        assertEquals("Espresso Shot", rows[0].title)
        assertEquals("₪6.90", rows[0].formattedPrice)
        assertTrue(rows[0].isAvailable)

        // Medium: unavailable -> falls back to default title and null price
        assertEquals(TipCatalog.PRODUCT_TIP_MEDIUM, rows[1].spec.productId)
        assertEquals("Double Espresso", rows[1].title)
        assertNull(rows[1].formattedPrice)
        assertFalse(rows[1].isAvailable)

        // Large: available with default title
        assertEquals(TipCatalog.PRODUCT_TIP_LARGE, rows[2].spec.productId)
        assertEquals("Bag of Coffee Beans", rows[2].title)
        assertEquals("₪34.90", rows[2].formattedPrice)
        assertTrue(rows[2].isAvailable)
    }

    @Test
    fun friendlyBillingErrorsAreClearAndActionable() {
        assertEquals("", TipCatalog.formatFriendlyBillingError(0))
        assertTrue(TipCatalog.formatFriendlyBillingError(3).contains("Google Play"))
        assertTrue(TipCatalog.formatFriendlyBillingError(12).contains("Retry"))
        assertTrue(TipCatalog.formatFriendlyBillingError(7).contains("previous coffee tip"))
    }
}
