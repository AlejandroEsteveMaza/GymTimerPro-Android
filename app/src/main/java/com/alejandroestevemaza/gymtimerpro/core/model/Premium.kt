package com.alejandroestevemaza.gymtimerpro.core.model

enum class PremiumPlanKind {
    Yearly,
    Monthly,
    Other,
}

enum class BillingPeriodUnit {
    Day,
    Week,
    Month,
    Year,
}

data class BillingPeriod(
    val value: Int,
    val unit: BillingPeriodUnit,
)

data class PremiumProduct(
    val id: String,
    val title: String,
    val formattedPrice: String,
    val offerToken: String,
    val planKind: PremiumPlanKind,
    val recurringPeriod: BillingPeriod?,
    val freeTrialPeriod: BillingPeriod?,
    val offer: PremiumOffer? = null,
)

enum class PremiumCatalogStatus { Loading, Available, Partial, ConnectionError, Unavailable }

enum class PremiumPurchaseError {
    ProductUnavailable,
    FailedVerification,
    UserCancelled,
    Pending,
    Reconciling,
    ConnectionUnavailable,
    Unknown,
}

sealed interface PremiumPurchaseResult {
    data object Success : PremiumPurchaseResult

    data class Failure(
        val error: PremiumPurchaseError,
    ) : PremiumPurchaseResult
}

sealed interface PremiumRestoreResult {
    data object Restored : PremiumRestoreResult
    data object NothingToRestore : PremiumRestoreResult

    data class Failure(
        val error: PremiumPurchaseError,
    ) : PremiumRestoreResult
}
