package com.alejandroestevemaza.gymtimerpro.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PremiumOfferPolicyTest {
    private val month = BillingPeriod(1, BillingPeriodUnit.Month)
    private val year = BillingPeriod(1, BillingPeriodUnit.Year)
    private val fortnight = BillingPeriod(2, BillingPeriodUnit.Week)

    @Test
    fun `paid base plan shows only recurring cost`() {
        val selected = selectPremiumOffers(listOf(monthly())).single()
        assertNull(selected.freeTrialPeriod)
        assertEquals("$0.99", selected.recurringPhase.formattedPrice)
        assertEquals("monthly", selected.offerToken)
    }

    @Test
    fun `eligible trial is attached only to the selected offer token`() {
        val trial = monthly().copy(
            offerId = "trial",
            offerToken = "trial-token",
            phases = listOf(PremiumPricePhase("$0.00", 0, "USD", fortnight, 1, false)) + monthly().phases,
        )
        val result = selectPremiumOffers(listOf(monthly(), trial, yearly()))
        assertNull(result[0].freeTrialPeriod)
        assertEquals(fortnight, result[1].freeTrialPeriod)
        assertEquals("trial-token", result[1].offerToken)
        assertEquals("trial", result[1].offerId)
    }

    @Test
    fun `offer ordering is stable and unexpected base plans cannot displace configured plans`() {
        val unexpected = monthly().copy(basePlanId = "unrelated", offerToken = "wrong-token")
        val paidOffer = monthly().copy(offerId = "discount", offerToken = "discount-token")
        val rows = listOf(unexpected, paidOffer, monthly(), yearly())
        val expected = listOf("yearly", "monthly")
        assertEquals(expected, selectPremiumOffers(rows).map(PremiumOffer::offerToken))
        assertEquals(expected, selectPremiumOffers(rows.reversed()).map(PremiumOffer::offerToken))
    }

    @Test
    fun `savings use twelve monthly renewals and identical currencies`() {
        assertEquals(7, annualSavingsPercent(monthly(), yearly()))
        assertNull(annualSavingsPercent(monthly(), yearly().copy(
            phases = listOf(yearly().recurringPhase.copy(currencyCode = "EUR")),
        )))
        assertNull(annualSavingsPercent(monthly(), yearly().copy(
            phases = listOf(yearly().recurringPhase.copy(amountMicros = 12_000_000)),
        )))
    }

    @Test
    fun `unsupported pricing phases and conflicting duplicate tokens are rejected`() {
        val free = PremiumPricePhase("$0.00", 0, "USD", fortnight, 1, false)
        val invalid = monthly().copy(phases = listOf(free))
        val conflicting = monthly().copy(offerToken = "different")
        assertTrue(selectPremiumOffers(listOf(invalid)).isEmpty())
        assertTrue(selectPremiumOffers(listOf(monthly(), conflicting)).isEmpty())
        assertFalse(selectPremiumOffers(listOf(monthly(), monthly())).isEmpty())
    }

    private fun monthly() = PremiumOffer(
        "premium", "premium-monthly", null, "monthly",
        listOf(PremiumPricePhase("$0.99", 990_000, "USD", month, 0, true)),
    )

    private fun yearly() = PremiumOffer(
        "premium", "premium-yearly", null, "yearly",
        listOf(PremiumPricePhase("$10.99", 10_990_000, "USD", year, 0, true)),
    )
}
