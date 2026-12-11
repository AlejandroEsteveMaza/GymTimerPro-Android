package com.alejandroestevemaza.gymtimerpro.data.preferences

import android.app.Activity
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriod
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriodUnit
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPlanKind
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumProduct
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseError
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseResult
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumRestoreResult
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallPlanDefaults
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

interface PremiumStateRepository {
    val isPro: Flow<Boolean>
    val productsById: StateFlow<Map<String, PremiumProduct>>
    val isLoading: StateFlow<Boolean>

    suspend fun refresh()
    suspend fun purchase(activity: Activity, productId: String): PremiumPurchaseResult
    suspend fun restorePurchases(): PremiumRestoreResult
}

class BillingPremiumStateRepository internal constructor(
    context: Context,
    private val repositoryScope: CoroutineScope,
    private val preferences: DataStore<Preferences>,
    clientFactory: (Context, PurchasesUpdatedListener) -> BillingClient,
    private val waitBeforeRetry: suspend (Long) -> Unit,
) : PremiumStateRepository {
    constructor(context: Context) : this(
        context,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        context.applicationContext.gymTimerProDataStore,
        ::createBillingClient,
        { delay(it) },
    )

    private val appContext = context.applicationContext
    private val connectionMutex = Mutex()
    private val purchaseMutex = Mutex()
    private val pendingPurchaseMutex = Mutex()
    private val reconciliationMutex = Mutex()
    private val acknowledgementMutex = Mutex()
    private val acknowledgementsInFlight = mutableSetOf<String>()
    private val acknowledgedTokens = mutableSetOf<String>()
    private val deferredAcknowledgements = mutableSetOf<String>()
    private val activePurchases = mutableMapOf<String, Purchase>()
    private val mutableProductsById = MutableStateFlow<Map<String, PremiumProduct>>(emptyMap())
    private val mutableIsLoading = MutableStateFlow(false)
    private val productDetailsById = mutableMapOf<String, ProductDetails>()
    private var pendingPurchaseResult: CompletableDeferred<PremiumPurchaseResult>? = null

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        repositoryScope.launch {
            handlePurchasesUpdated(
                billingResult = billingResult,
                purchases = purchases.orEmpty(),
            )
        }
    }

    override val isPro: Flow<Boolean> = preferences.data
        .map { preferences -> preferences[PreferencesKeys.cachedIsPro] ?: false }
        .distinctUntilChanged()

    override val productsById: StateFlow<Map<String, PremiumProduct>> = mutableProductsById.asStateFlow()
    override val isLoading: StateFlow<Boolean> = mutableIsLoading.asStateFlow()

    private val billingClient = clientFactory(appContext, purchasesUpdatedListener)

    init {
        repositoryScope.launch {
            refresh()
        }
    }

    override suspend fun refresh() {
        mutableIsLoading.value = true
        try {
            acknowledgementMutex.withLock { deferredAcknowledgements.clear() }
            if (!ensureConnection()) return
            reconcileEntitlements()
            loadProductsIfNeeded()
        } finally {
            mutableIsLoading.value = false
        }
    }

    override suspend fun purchase(
        activity: Activity,
        productId: String,
    ): PremiumPurchaseResult = purchaseMutex.withLock {
        if (!ensureConnection()) {
            return PremiumPurchaseResult.Failure(PremiumPurchaseError.Unknown)
        }

        loadProductsIfNeeded()

        val productDetails = productDetailsById[productId]
            ?: return PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)
        val premiumProduct = mutableProductsById.value[productId]
            ?: return PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)

        val deferred = CompletableDeferred<PremiumPurchaseResult>()
        val previousDeferred = pendingPurchaseMutex.withLock {
            val current = pendingPurchaseResult
            if (current == null) {
                pendingPurchaseResult = deferred
            }
            current
        }
        if (previousDeferred != null) {
            return PremiumPurchaseResult.Failure(PremiumPurchaseError.Unknown)
        }

        val billingFlowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(
                listOf(
                    BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(productDetails)
                        .setOfferToken(premiumProduct.offerToken)
                        .build()
                )
            )
            .build()

        val launchResult = billingClient.launchBillingFlow(activity, billingFlowParams)
        if (launchResult.responseCode != BillingClient.BillingResponseCode.OK) {
            clearPendingPurchaseResult(deferred)
            if (launchResult.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                return if (reconcileEntitlements()) {
                    PremiumPurchaseResult.Success
                } else {
                    PremiumPurchaseResult.Failure(PremiumPurchaseError.Unknown)
                }
            }
            return PremiumPurchaseResult.Failure(mapResponseCode(launchResult.responseCode))
        }

        deferred.await()
    }

    override suspend fun restorePurchases(): PremiumRestoreResult {
        acknowledgementMutex.withLock { deferredAcknowledgements.clear() }
        return if (!ensureConnection()) {
            PremiumRestoreResult.Failure(PremiumPurchaseError.Unknown)
        } else {
            try {
                if (reconcileEntitlements()) {
                    PremiumRestoreResult.Restored
                } else {
                    PremiumRestoreResult.NothingToRestore
                }
            } catch (_: Throwable) {
                PremiumRestoreResult.Failure(PremiumPurchaseError.Unknown)
            }
        }
    }

    private suspend fun handlePurchasesUpdated(
        billingResult: BillingResult,
        purchases: List<Purchase>,
    ) {
        val deferred = pendingPurchaseMutex.withLock {
            pendingPurchaseResult.also {
                pendingPurchaseResult = null
            }
        }

        val result = when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> handleSuccessfulPurchaseUpdate(purchases)
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                PremiumPurchaseResult.Failure(PremiumPurchaseError.UserCancelled)
            }
            BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> {
                PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)
            }
            else -> PremiumPurchaseResult.Failure(PremiumPurchaseError.Unknown)
        }

        if (deferred != null) {
            deferred.complete(result)
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
            reconcileEntitlements()
        }
    }

    private suspend fun handleSuccessfulPurchaseUpdate(
        purchases: List<Purchase>,
    ): PremiumPurchaseResult = reconciliationMutex.withLock {
        val premiumPurchases = purchases.filter { purchase ->
            purchase.products.any { productId -> productId in PaywallPlanDefaults.proProductIds }
        }
        if (premiumPurchases.isEmpty()) {
            return@withLock PremiumPurchaseResult.Failure(PremiumPurchaseError.FailedVerification)
        }
        if (premiumPurchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }) {
            return@withLock PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending)
        }

        val confirmed = premiumPurchases.filter { it.isConfirmedPremium() }
        if (confirmed.isEmpty()) {
            return@withLock PremiumPurchaseResult.Failure(PremiumPurchaseError.FailedVerification)
        }
        acknowledgementMutex.withLock {
            confirmed.forEach { purchase ->
                activePurchases[purchase.purchaseToken] = purchase
                if (purchase.isAcknowledged) acknowledgedTokens += purchase.purchaseToken
            }
        }
        try {
            updateCachedIsPro(true)
        } finally {
            // A local cache write must not prevent acknowledging a paid purchase.
            confirmed.forEach { acknowledgeIfNeeded(it) }
        }
        repositoryScope.launch { reconcileEntitlements() }
        PremiumPurchaseResult.Success
    }

    private suspend fun loadProductsIfNeeded() {
        if (mutableProductsById.value.isNotEmpty()) return
        if (!ensureConnection()) return

        val allProductDetails = queryProductDetails()
        productDetailsById.clear()
        val premiumProducts = mutableListOf<PremiumProduct>()
        for (productDetails in allProductDetails) {
            val products = expandProductDetails(productDetails)
            for (product in products) {
                productDetailsById[product.id] = productDetails
                premiumProducts.add(product)
            }
        }
        mutableProductsById.value = premiumProducts.associateBy(PremiumProduct::id)
    }

    private suspend fun queryProductDetails(): List<ProductDetails> = suspendCancellableCoroutine { continuation ->
        val productList = listOf(
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PaywallPlanDefaults.subscriptionProductId)
                .setProductType(BillingClient.ProductType.SUBS)
                .build()
        )
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(productList)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, productDetailsResult ->
            if (continuation.isActive) {
                continuation.resume(
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        productDetailsResult.productDetailsList
                    } else {
                        emptyList()
                    }
                )
            }
        }
    }

    // Un producto de Play Console puede tener varios base plans (mensual, anual…).
    // Esta función los expande en un PremiumProduct por cada periodo de facturación distinto,
    // eligiendo la oferta con prueba gratis si existe.
    private fun expandProductDetails(productDetails: ProductDetails): List<PremiumProduct> {
        val offers = productDetails.subscriptionOfferDetails.orEmpty()
        val offersByPeriod = offers.groupBy { offer ->
            offer.pricingPhases.pricingPhaseList
                .lastOrNull { phase -> phase.priceAmountMicros > 0L }
                ?.billingPeriod
                ?: offer.pricingPhases.pricingPhaseList.lastOrNull()?.billingPeriod
        }
        return offersByPeriod.mapNotNull { (_, periodOffers) ->
            val selectedOffer = periodOffers.firstOrNull { offer ->
                offer.pricingPhases.pricingPhaseList.any { phase -> phase.priceAmountMicros == 0L }
            } ?: periodOffers.firstOrNull() ?: return@mapNotNull null
            toPremiumProductFromOffer(productDetails, selectedOffer)
        }
    }

    private fun toPremiumProductFromOffer(
        productDetails: ProductDetails,
        offer: ProductDetails.SubscriptionOfferDetails,
    ): PremiumProduct? {
        val recurringPhase = offer.pricingPhases.pricingPhaseList
            .lastOrNull { phase -> phase.priceAmountMicros > 0L }
            ?: offer.pricingPhases.pricingPhaseList.lastOrNull()
            ?: return null
        val freeTrialPhase = offer.pricingPhases.pricingPhaseList
            .firstOrNull { phase -> phase.priceAmountMicros == 0L }

        val planKind = inferPlanKind(recurringPhase.billingPeriod)
        val virtualId = when (planKind) {
            PremiumPlanKind.Yearly -> PaywallPlanDefaults.yearlyProductId
            PremiumPlanKind.Monthly -> PaywallPlanDefaults.monthlyProductId
            else -> return null
        }

        return PremiumProduct(
            id = virtualId,
            title = productDetails.title,
            formattedPrice = recurringPhase.formattedPrice,
            offerToken = offer.offerToken,
            planKind = planKind,
            recurringPeriod = recurringPhase.billingPeriod.toBillingPeriod(),
            freeTrialPeriod = freeTrialPhase?.billingPeriod?.toBillingPeriod(),
        )
    }

    private fun inferPlanKind(billingPeriod: String): PremiumPlanKind = when {
        billingPeriod.contains("Y") -> PremiumPlanKind.Yearly
        billingPeriod.contains("M") -> PremiumPlanKind.Monthly
        else -> PremiumPlanKind.Other
    }

    private suspend fun reconcileEntitlements(): Boolean =
        refreshOwnedPurchases() ?: isPro.first()

    private suspend fun refreshOwnedPurchases(): Boolean? = reconciliationMutex.withLock {
        if (!ensureConnection()) return@withLock null
        val purchases = queryCurrentPurchases() ?: return@withLock null
        val activePremiumPurchases = purchases.filter { it.isConfirmedPremium() }
        acknowledgementMutex.withLock {
            activePurchases.clear()
            activePremiumPurchases.forEach { purchase ->
                activePurchases[purchase.purchaseToken] = purchase
                if (purchase.isAcknowledged) acknowledgedTokens += purchase.purchaseToken
            }
        }
        val hasPro = activePremiumPurchases.isNotEmpty()
        // Entitlement follows Play ownership, not the acknowledgment network response.
        try {
            updateCachedIsPro(hasPro)
        } finally {
            activePremiumPurchases.forEach { acknowledgeIfNeeded(it) }
        }
        hasPro
    }

    private suspend fun queryCurrentPurchases(): List<Purchase>? = suspendCancellableCoroutine { continuation ->
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchasesList ->
            if (continuation.isActive) {
                continuation.resume(
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        purchasesList
                    } else {
                        null
                    }
                )
            }
        }
    }

    private suspend fun acknowledgeIfNeeded(purchase: Purchase) {
        if (!purchase.isConfirmedPremium() || purchase.isAcknowledged) return
        val token = purchase.purchaseToken
        val shouldStart = acknowledgementMutex.withLock {
            token !in acknowledgedTokens && token !in deferredAcknowledgements &&
                acknowledgementsInFlight.add(token)
        }
        if (!shouldStart) return
        repositoryScope.launch {
            var acknowledged = false
            try {
                acknowledged = acknowledgeWithRetry(token)
            } finally {
                withContext(NonCancellable) {
                    acknowledgementMutex.withLock {
                        acknowledgementsInFlight.remove(token)
                        if (!acknowledged) deferredAcknowledgements += token
                    }
                }
            }
        }
    }

    private suspend fun acknowledgeWithRetry(token: String): Boolean {
        repeat(3) { attempt ->
            val current = acknowledgementMutex.withLock {
                if (token in acknowledgedTokens) return true
                activePurchases[token]
            }
            if (current == null || !current.isConfirmedPremium()) return false
            // Await Billing's callback before retrying; cancelling a local wait cannot
            // cancel the SDK request and could overlap acknowledgments for this token.
            val result = if (ensureConnection()) acknowledgeOnce(token)
                else BillingResult.newBuilder()
                    .setResponseCode(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED).build()

            when (result.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    acknowledgementMutex.withLock { acknowledgedTokens += token }
                    return true
                }
                BillingClient.BillingResponseCode.ITEM_NOT_OWNED -> {
                    // Refresh Play's ownership cache before trying this token again.
                    if (refreshOwnedPurchases() == null) return false
                    acknowledgementMutex.withLock {
                        if (token in acknowledgedTokens) return true
                        if (token !in activePurchases) return false
                    }
                }
                BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
                BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
                BillingClient.BillingResponseCode.NETWORK_ERROR,
                BillingClient.BillingResponseCode.ERROR -> Unit
                else -> return false
            }
            if (attempt < 2) waitBeforeRetry(2_000L shl attempt)
        }
        // A later foreground refresh, restore, or process restart gets a new retry budget.
        return false
    }

    private fun Purchase.isConfirmedPremium(): Boolean =
        purchaseState == Purchase.PurchaseState.PURCHASED && purchaseToken.isNotBlank() &&
            products.any { it in PaywallPlanDefaults.proProductIds }

    private suspend fun acknowledgeOnce(token: String): BillingResult =
        suspendCancellableCoroutine { continuation ->
            val params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(token)
                .build()

            billingClient.acknowledgePurchase(params) { result ->
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            }
        }

    private suspend fun ensureConnection(): Boolean = connectionMutex.withLock {
        if (billingClient.isReady) {
            return@withLock true
        }

        suspendCancellableCoroutine { continuation ->
            billingClient.startConnection(
                object : BillingClientStateListener {
                    override fun onBillingSetupFinished(billingResult: BillingResult) {
                        if (continuation.isActive) {
                            continuation.resume(
                                billingResult.responseCode == BillingClient.BillingResponseCode.OK
                            )
                        }
                    }

                    override fun onBillingServiceDisconnected() {
                        if (continuation.isActive) {
                            continuation.resume(false)
                        }
                    }
                }
            )
        }
    }

    private suspend fun clearPendingPurchaseResult(
        deferred: CompletableDeferred<PremiumPurchaseResult>,
    ) {
        pendingPurchaseMutex.withLock {
            if (pendingPurchaseResult === deferred) {
                pendingPurchaseResult = null
            }
        }
    }

    private fun mapResponseCode(responseCode: Int): PremiumPurchaseError = when (responseCode) {
        BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> PremiumPurchaseError.ProductUnavailable
        BillingClient.BillingResponseCode.USER_CANCELED -> PremiumPurchaseError.UserCancelled
        else -> PremiumPurchaseError.Unknown
    }

    private suspend fun updateCachedIsPro(isPro: Boolean) {
        preferences.edit { preferences ->
            preferences[PreferencesKeys.cachedIsPro] = isPro
        }
    }
}

private fun createBillingClient(context: Context, listener: PurchasesUpdatedListener): BillingClient =
    BillingClient.newBuilder(context)
        .setListener(listener)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
        )
        .enableAutoServiceReconnection()
        .build()

private fun String.toBillingPeriod(): BillingPeriod? {
    val match = ISO_PERIOD_REGEX.matchEntire(this) ?: return null
    val value = listOfNotNull(
        match.groups[1]?.value?.toIntOrNull()?.let { BillingPeriod(it, BillingPeriodUnit.Year) },
        match.groups[2]?.value?.toIntOrNull()?.let { BillingPeriod(it, BillingPeriodUnit.Month) },
        match.groups[3]?.value?.toIntOrNull()?.let { BillingPeriod(it, BillingPeriodUnit.Week) },
        match.groups[4]?.value?.toIntOrNull()?.let { BillingPeriod(it, BillingPeriodUnit.Day) },
    )
    return value.firstOrNull()
}

private val ISO_PERIOD_REGEX = Regex("^P(?:(\\d+)Y)?(?:(\\d+)M)?(?:(\\d+)W)?(?:(\\d+)D)?$")
