package com.alejandroestevemaza.gymtimerpro.feature.paywall

import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallInfoLevel
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallPlanDefaults
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallPresentationRequest
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallSecondaryAction
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.copySpec
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseError
import com.alejandroestevemaza.gymtimerpro.feature.paywall.ui.PaywallUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaywallCopyMatrixContractTest {

    @Test
    fun `cancelled checkout is nonmodal while payment failures still surface`() {
        val state = PaywallUiState(PaywallPresentationRequest(PaywallInfoLevel.Standard, 16, 16))
        val cancelled = state.copy(purchaseError = PremiumPurchaseError.UserCancelled)
        assertEquals(PremiumPurchaseError.UserCancelled, cancelled.purchaseError)
        assertNull(cancelled.modalPurchaseError)
        assertEquals(PremiumPurchaseError.Unknown,
            state.copy(purchaseError = PremiumPurchaseError.Unknown).modalPurchaseError)
    }

    @Test
    fun `copy matrix covers all info levels below and at the daily limit`() {
        val cases = listOf(
            Case(PaywallInfoLevel.Light, consumedToday = 4, hasIncludeSection = false),
            Case(PaywallInfoLevel.Light, consumedToday = 16, hasIncludeSection = false),
            Case(PaywallInfoLevel.Standard, consumedToday = 4, hasIncludeSection = false),
            Case(PaywallInfoLevel.Standard, consumedToday = 16, hasIncludeSection = false),
            Case(PaywallInfoLevel.Detailed, consumedToday = 4, hasIncludeSection = true),
            Case(PaywallInfoLevel.Detailed, consumedToday = 16, hasIncludeSection = true),
        )

        cases.forEach { case ->
            val request = PaywallPresentationRequest(
                infoLevel = case.infoLevel,
                dailyLimit = 16,
                consumedToday = case.consumedToday,
            )
            val spec = request.infoLevel.copySpec()

            assertEquals("Every variant must include 3 bullet lines", 3, spec.bulletRes.size)
            assertNull("Monthly badge must remain null by contract", spec.monthlyBadgeRes)
            assertEquals("Secondary action contract changed unexpectedly", PaywallSecondaryAction.Dismiss, spec.ctaSecondaryAction)

            assertNotNull("Every info level must expose a dismiss CTA for $case", spec.ctaSecondaryRes)

            if (case.hasIncludeSection) {
                assertNotNull("Missing include section title for $case", spec.includeSectionTitleRes)
                assertEquals("Detailed variants must expose 6 include rows", 6, spec.includeItemRes.size)
            } else {
                assertNull("Unexpected include section title for $case", spec.includeSectionTitleRes)
                assertTrue("Unexpected include rows for $case", spec.includeItemRes.isEmpty())
            }
        }
    }

    @Test
    fun `yearly plan is selected by default when present`() {
        val defaultWhenBoth = PaywallPlanDefaults.defaultProductId(
            availableIds = listOf(PaywallPlanDefaults.monthlyProductId, PaywallPlanDefaults.yearlyProductId),
        )
        assertEquals(PaywallPlanDefaults.yearlyProductId, defaultWhenBoth)

        val defaultWhenOnlyMonthly = PaywallPlanDefaults.defaultProductId(
            availableIds = listOf(PaywallPlanDefaults.monthlyProductId),
        )
        assertEquals(PaywallPlanDefaults.monthlyProductId, defaultWhenOnlyMonthly)
    }
}

private data class Case(
    val infoLevel: PaywallInfoLevel,
    val consumedToday: Int,
    val hasIncludeSection: Boolean,
)
