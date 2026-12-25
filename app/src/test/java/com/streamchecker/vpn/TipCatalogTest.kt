package com.streamchecker.vpn

import com.streamchecker.vpn.billing.TipCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TipCatalogTest {

    @Test
    fun payPalHandleAndBaseUrlPointToIdanDrinksTea() {
        assertEquals("IdanDrinksTea", TipCatalog.PAYPAL_HANDLE)
        assertEquals("https://paypal.me/IdanDrinksTea", TipCatalog.PAYPAL_BASE_URL)
    }

    @Test
    fun buildPayPalUrlHandlesPresetAndCustomAmounts() {
        assertEquals("https://paypal.me/IdanDrinksTea/3", TipCatalog.buildPayPalUrl(3))
        assertEquals("https://paypal.me/IdanDrinksTea/5", TipCatalog.buildPayPalUrl(5))
        assertEquals("https://paypal.me/IdanDrinksTea/10", TipCatalog.buildPayPalUrl(10))
        assertEquals("https://paypal.me/IdanDrinksTea", TipCatalog.buildPayPalUrl(null))
        assertEquals("https://paypal.me/IdanDrinksTea", TipCatalog.buildPayPalUrl(0))
        assertEquals("https://paypal.me/IdanDrinksTea", TipCatalog.buildPayPalUrl(-5))
    }

    @Test
    fun tipOptionsAreValidAndPolicySafe() {
        val options = TipCatalog.options
        assertEquals(4, options.size)
        assertEquals(options.size, options.map { it.id }.toSet().size)

        for (option in options) {
            assertTrue("Expected PayPal.Me URL for ${option.id}", option.url.startsWith(TipCatalog.PAYPAL_BASE_URL))
            assertTrue(option.title.isNotBlank())
            assertTrue(option.subtitle.isNotBlank())
            assertTrue(option.amountLabel.isNotBlank())
            // Google Play peer-to-peer tip policy: avoid "donate" / "donation" terminology
            assertFalse(option.title.contains("donat", ignoreCase = true))
            assertFalse(option.subtitle.contains("donat", ignoreCase = true))
        }

        assertEquals("https://paypal.me/IdanDrinksTea/3", options[0].url)
        assertEquals("https://paypal.me/IdanDrinksTea/5", options[1].url)
        assertEquals("https://paypal.me/IdanDrinksTea/10", options[2].url)
        assertEquals("https://paypal.me/IdanDrinksTea", options[3].url)
    }
}
