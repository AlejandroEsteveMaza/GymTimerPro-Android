package com.alejandroestevemaza.gymtimerpro.core.model

import java.math.BigInteger

internal const val PREMIUM_SUBSCRIPTION_ID = "premium"
internal const val PREMIUM_MONTHLY_BASE_PLAN = "premium-monthly"
internal const val PREMIUM_YEARLY_BASE_PLAN = "premium-yearly"

data class PremiumPricePhase(
    val formattedPrice: String,
    val amountMicros: Long,
    val currencyCode: String,
    val period: BillingPeriod,
    val cycles: Int,
    val recursIndefinitely: Boolean,
)

data class PremiumOffer(
    val productId: String,
    val basePlanId: String,
    val offerId: String?,
    val offerToken: String,
    val phases: List<PremiumPricePhase>,
) {
    val recurringPhase: PremiumPricePhase get() = phases.last()
    val freeTrialPeriod: BillingPeriod?
        get() = phases.firstOrNull()?.takeIf { it.amountMicros == 0L && it.cycles == 1 }?.period

    fun isSupported(): Boolean {
        if (productId != PREMIUM_SUBSCRIPTION_ID || offerToken.isBlank() || phases.isEmpty()) return false
        val expectedPeriod = when (basePlanId) {
            PREMIUM_YEARLY_BASE_PLAN -> BillingPeriod(1, BillingPeriodUnit.Year)
            PREMIUM_MONTHLY_BASE_PLAN -> BillingPeriod(1, BillingPeriodUnit.Month)
            else -> return false
        }
        val recurring = recurringPhase
        if (!recurring.recursIndefinitely || recurring.cycles != 0 ||
            recurring.period != expectedPeriod || recurring.amountMicros <= 0 ||
            recurring.currencyCode.isBlank()
        ) return false
        if (offerId == null && phases.size != 1) return false
        return phases.withIndex().all { (index, phase) ->
            phase.formattedPrice.isNotBlank() && phase.period.value > 0 &&
                phase.currencyCode == recurring.currencyCode && phase.amountMicros >= 0 &&
                (index == phases.lastIndex || (!phase.recursIndefinitely && phase.cycles > 0)) &&
                (phase.amountMicros != 0L || (index == 0 && phase.cycles == 1))
        }
    }
}

internal fun selectPremiumOffers(offers: List<PremiumOffer>): List<PremiumOffer> {
    val unique = offers.filter(PremiumOffer::isSupported).distinct()
        .groupBy { it.basePlanId to it.offerId }
        .values.mapNotNull { it.singleOrNull() }
    return listOf(PREMIUM_YEARLY_BASE_PLAN, PREMIUM_MONTHLY_BASE_PLAN).mapNotNull { plan ->
        unique.filter { it.basePlanId == plan }.minWithOrNull(
            compareBy<PremiumOffer> {
                when {
                    it.freeTrialPeriod != null -> 0
                    it.offerId == null -> 1
                    else -> 2
                }
            }.thenBy { it.offerId.orEmpty() }
        )
    }
}

internal fun annualSavingsPercent(monthly: PremiumOffer, yearly: PremiumOffer): Int? {
    if (!monthly.isSupported() || !yearly.isSupported() ||
        monthly.basePlanId != PREMIUM_MONTHLY_BASE_PLAN || yearly.basePlanId != PREMIUM_YEARLY_BASE_PLAN
    ) return null
    val month = monthly.recurringPhase
    val year = yearly.recurringPhase
    if (month.currencyCode != year.currencyCode) return null
    val twelveMonths = BigInteger.valueOf(month.amountMicros).multiply(BigInteger.valueOf(12))
    val savings = twelveMonths.subtract(BigInteger.valueOf(year.amountMicros))
    if (savings.signum() <= 0) return null
    return savings.multiply(BigInteger.valueOf(100)).divide(twelveMonths).toInt().takeIf { it > 0 }
}
