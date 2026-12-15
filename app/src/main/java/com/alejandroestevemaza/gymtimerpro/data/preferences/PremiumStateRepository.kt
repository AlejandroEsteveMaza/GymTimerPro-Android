package com.alejandroestevemaza.gymtimerpro.data.preferences

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriod
import com.alejandroestevemaza.gymtimerpro.core.model.BillingPeriodUnit
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPlanKind
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumCatalogStatus
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumOffer
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPricePhase
import com.alejandroestevemaza.gymtimerpro.core.model.PREMIUM_YEARLY_BASE_PLAN
import com.alejandroestevemaza.gymtimerpro.core.model.selectPremiumOffers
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
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

interface PremiumStateRepository {
    val isPro: Flow<Boolean>
    val productsById: StateFlow<Map<String, PremiumProduct>>
    val isLoading: StateFlow<Boolean>
    val catalogStatus: StateFlow<PremiumCatalogStatus>
    val checkoutBlocked: StateFlow<Boolean>

    suspend fun refresh()
    suspend fun purchase(activity: Activity, productId: String, displayed: PremiumProduct? = null): PremiumPurchaseResult
    suspend fun restorePurchases(): PremiumRestoreResult
}

@OptIn(ExperimentalCoroutinesApi::class)
class BillingPremiumStateRepository internal constructor(
    context: Context,
    private val repositoryScope: CoroutineScope,
    private val preferences: DataStore<Preferences>,
    clientFactory: (Context, PurchasesUpdatedListener) -> BillingClient,
    private val waitBeforeRetry: suspend (Long) -> Unit,
    private val checkoutTimeoutMillis: Long = 90_000L,
    private val nowMillis: () -> Long = System::currentTimeMillis,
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
    private val catalogMutex = Mutex()
    private val pendingPurchaseMutex = Mutex()
    private val reconciliationMutex = Mutex()
    private val entitlementExpiryMutex = Mutex()
    private val acknowledgementMutex = Mutex()
    private val acknowledgementsInFlight = mutableSetOf<String>()
    private val acknowledgedTokens = mutableSetOf<String>()
    private val deferredAcknowledgements = mutableSetOf<String>()
    private val activePurchases = mutableMapOf<String, Purchase>()
    private val mutableProductsById = MutableStateFlow<Map<String, PremiumProduct>>(emptyMap())
    private val mutableIsLoading = MutableStateFlow(false)
    private val mutableCatalogStatus = MutableStateFlow(PremiumCatalogStatus.Loading)
    private val mutableCheckoutBlocked = MutableStateFlow(false)
    private val observedPending = MutableStateFlow(false)
    private val verifiedOwnership = MutableStateFlow<Pair<Boolean, Long>?>(null)
    private var ownershipRevision = 0L // Guarded by reconciliationMutex.
    private var appliedOwnershipRevision = 0L
    private var pendingOwnershipRevision = 0L // Guarded by reconciliationMutex.
    private val inFlightOwnership = mutableSetOf<Long>() // Guarded by reconciliationMutex.
    private var deferredAbsence: Pair<Long, List<Purchase>>? = null
    private var catalogLoadedAt = 0L
    private var entries = emptyMap<String, Pair<ProductDetails, PremiumProduct>>()
    private var pendingPurchaseResult: CompletableDeferred<PremiumPurchaseResult>? = null

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        repositoryScope.launch {
            handlePurchasesUpdated(
                billingResult = billingResult,
                purchases = purchases.orEmpty(),
            )
        }
    }

    override val isPro: Flow<Boolean> = combine(
        verifiedOwnership,
        preferences.data.catch { error ->
            if (error !is IOException) throw error
            emit(emptyPreferences())
        },
    ) { verified, cached ->
        verified ?: ((cached[PreferencesKeys.cachedIsPro] == true) to
            (cached[PreferencesKeys.proVerifiedAtMillis] ?: 0L))
    }.transformLatest { (owns, verifiedAt) ->
        if (!owns || verifiedAt <= 0) {
            emit(false)
            return@transformLatest
        }
        val age = nowMillis() - verifiedAt
        if (age in 0 until OFFLINE_PRO_MILLIS) {
            emit(true)
            delay(OFFLINE_PRO_MILLIS - age)
        }
        // A new verified snapshot cancels this transform. Keep the bounded Play check
        // in repositoryScope so its cache write and acknowledgment can still finish.
        emit(repositoryScope.async { reverifyExpiredEntitlement() }.await())
    }.distinctUntilChanged()

    private suspend fun reverifyExpiredEntitlement(): Boolean = entitlementExpiryMutex.withLock {
        fun currentDecision(): Boolean? = verifiedOwnership.value?.let { (owned, verifiedAt) ->
            when {
                !owned -> false
                nowMillis() - verifiedAt in 0 until OFFLINE_PRO_MILLIS -> true
                else -> null
            }
        }
        currentDecision() ?: refreshOwnedPurchases() ?: currentDecision() ?: false
    }

    override val productsById: StateFlow<Map<String, PremiumProduct>> = mutableProductsById.asStateFlow()
    override val isLoading: StateFlow<Boolean> = mutableIsLoading.asStateFlow()
    override val catalogStatus: StateFlow<PremiumCatalogStatus> = mutableCatalogStatus.asStateFlow()
    override val checkoutBlocked: StateFlow<Boolean> = mutableCheckoutBlocked.asStateFlow()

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
            coroutineScope {
                launch { loadProducts(force = true) }
                refreshOwnedPurchases()
            }
        } finally {
            mutableIsLoading.value = false
        }
    }

    override suspend fun purchase(
        activity: Activity,
        productId: String,
        displayed: PremiumProduct?,
    ): PremiumPurchaseResult {
        if (!purchaseMutex.tryLock()) return PremiumPurchaseResult.Failure(PremiumPurchaseError.Reconciling)
        try {
            return purchaseLocked(activity, productId, displayed)
        } finally {
            purchaseMutex.unlock()
        }
    }

    private suspend fun purchaseLocked(
        activity: Activity,
        productId: String,
        displayed: PremiumProduct?,
    ): PremiumPurchaseResult {
        if (mutableCheckoutBlocked.value) {
            val ownership = refreshOwnedPurchases()
            return if (ownership == true) PremiumPurchaseResult.Success
            else PremiumPurchaseResult.Failure(if (observedPending.value) PremiumPurchaseError.Pending
                else PremiumPurchaseError.Reconciling)
        }
        if (!ensureConnection()) {
            return PremiumPurchaseResult.Failure(PremiumPurchaseError.ConnectionUnavailable)
        }

        loadProducts(force = false)
        val (productDetails, premiumProduct) = catalogMutex.withLock { entries[productId] }
            ?: return PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)
        if (displayed != null && displayed != premiumProduct) {
            return PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)
        }

        val deferred = CompletableDeferred<PremiumPurchaseResult>()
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

        val launchResult = try {
            pendingPurchaseMutex.withLock {
                if (observedPending.value) return PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending)
                if (pendingPurchaseResult != null) return PremiumPurchaseResult.Failure(PremiumPurchaseError.Reconciling)
                pendingPurchaseResult = deferred
                mutableCheckoutBlocked.value = true
                billingClient.launchBillingFlow(activity, billingFlowParams)
            }
        } catch (_: IllegalStateException) {
            // A thrown launch does not prove that Play left no transaction.
            repositoryScope.launch { refreshOwnedPurchases() }
            return PremiumPurchaseResult.Failure(PremiumPurchaseError.Reconciling)
        }
        if (launchResult.responseCode != BillingClient.BillingResponseCode.OK) {
            // An immediate non-OK result did not launch a new Play UI. Only an
            // accepted launch with an unknown callback outcome retains its waiter.
            clearPendingPurchaseResult(deferred)
            if (launchResult.responseCode == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
                return when (refreshOwnedPurchases()) {
                    true -> PremiumPurchaseResult.Success
                    false -> PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable)
                    null -> PremiumPurchaseResult.Failure(PremiumPurchaseError.ConnectionUnavailable)
                }
            }
            return PremiumPurchaseResult.Failure(mapResponseCode(launchResult.responseCode))
        }

        return withTimeoutOrNull(checkoutTimeoutMillis) { deferred.await() } ?: run {
            repositoryScope.launch { refreshOwnedPurchases() }
            PremiumPurchaseResult.Failure(PremiumPurchaseError.Reconciling)
        }
    }

    override suspend fun restorePurchases(): PremiumRestoreResult {
        acknowledgementMutex.withLock { deferredAcknowledgements.clear() }
        return when (refreshOwnedPurchases()) {
            true -> PremiumRestoreResult.Restored
            false -> PremiumRestoreResult.NothingToRestore
            null -> PremiumRestoreResult.Failure(PremiumPurchaseError.ConnectionUnavailable)
        }
    }

    private suspend fun handlePurchasesUpdated(
        billingResult: BillingResult,
        purchases: List<Purchase>,
    ) {
        val deferred = pendingPurchaseMutex.withLock { pendingPurchaseResult }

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
            clearPendingPurchaseResult(deferred)
            deferred.complete(result)
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
            refreshOwnedPurchases()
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
        val confirmed = premiumPurchases.filter { it.isConfirmedPremium() }
        if (confirmed.isEmpty()) {
            if (premiumPurchases.any { it.isPendingPremium() }) {
                appliedOwnershipRevision = ++ownershipRevision
                applyCheckoutOwnership(appliedOwnershipRevision, hasPending = true, hasPro = false)
                return@withLock PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending)
            }
            return@withLock PremiumPurchaseResult.Failure(PremiumPurchaseError.FailedVerification)
        }
        appliedOwnershipRevision = ++ownershipRevision
        acknowledgementMutex.withLock {
            confirmed.forEach { purchase ->
                if (purchase.purchaseToken !in activePurchases) deferredAcknowledgements -= purchase.purchaseToken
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
        repositoryScope.launch { refreshOwnedPurchases() }
        PremiumPurchaseResult.Success
    }

    private suspend fun loadProducts(force: Boolean) = catalogMutex.withLock {
        val age = nowMillis() - catalogLoadedAt
        if (!force && entries.isNotEmpty() && age in 0 until CATALOG_MILLIS) return@withLock
        val catalog = if (ensureConnection()) queryProductDetails() else null
        entries = catalog.orEmpty().flatMap { productDetails ->
            selectPremiumOffers(productDetails.subscriptionOfferDetails.orEmpty().mapNotNull { offer ->
                toPremiumOffer(productDetails, offer)
            }).map { offer ->
                val yearly = offer.basePlanId == PREMIUM_YEARLY_BASE_PLAN
                val product = PremiumProduct(
                    id = if (yearly) PaywallPlanDefaults.yearlyProductId else PaywallPlanDefaults.monthlyProductId,
                    title = productDetails.title,
                    formattedPrice = offer.recurringPhase.formattedPrice,
                    offerToken = offer.offerToken,
                    planKind = if (yearly) PremiumPlanKind.Yearly else PremiumPlanKind.Monthly,
                    recurringPeriod = offer.recurringPhase.period,
                    freeTrialPeriod = offer.freeTrialPeriod,
                    offer = offer,
                )
                product.id to (productDetails to product)
            }
        }.groupBy({ it.first }, { it.second }).mapNotNull { (id, rows) ->
            rows.singleOrNull()?.let { id to it }
        }.toMap()
        catalogLoadedAt = nowMillis()
        mutableProductsById.value = entries.mapValues { it.value.second }
        mutableCatalogStatus.value = when {
            catalog == null -> PremiumCatalogStatus.ConnectionError
            entries.isEmpty() -> PremiumCatalogStatus.Unavailable
            entries.size == 1 -> PremiumCatalogStatus.Partial
            else -> PremiumCatalogStatus.Available
        }
    }

    private suspend fun queryProductDetails(): List<ProductDetails>? = withTimeoutOrNull(BILLING_REQUEST_MILLIS) {
        suspendCancellableCoroutine { continuation ->
            val product = QueryProductDetailsParams.Product.newBuilder()
                .setProductId(PaywallPlanDefaults.subscriptionProductId).setProductType(BillingClient.ProductType.SUBS)
                .build()
            val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
            billingClient.queryProductDetailsAsync(params) { result, details ->
                if (continuation.isActive) {
                    continuation.resume(when (result.responseCode) {
                        BillingClient.BillingResponseCode.OK -> details.productDetailsList
                        BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> emptyList()
                        else -> null
                    })
                }
            }
        }
    }

    private fun toPremiumOffer(
        productDetails: ProductDetails,
        offer: ProductDetails.SubscriptionOfferDetails,
    ): PremiumOffer? {
        return PremiumOffer(
            productId = productDetails.productId,
            basePlanId = offer.basePlanId,
            offerId = offer.offerId,
            offerToken = offer.offerToken,
            phases = offer.pricingPhases.pricingPhaseList.map { phase ->
                val period = phase.billingPeriod.toBillingPeriod() ?: return null
                PremiumPricePhase(
                    phase.formattedPrice, phase.priceAmountMicros, phase.priceCurrencyCode, period,
                    phase.billingCycleCount, phase.recurrenceMode == ProductDetails.RecurrenceMode.INFINITE_RECURRING,
                )
            },
        )
    }

    // No SDK round trip under reconciliationMutex: a purchase callback must be able to
    // invalidate this query and grant access even if Play never delivers the query callback.
    private suspend fun refreshOwnedPurchases(): Boolean? {
        if (!ensureConnection()) return null
        val revision = reconciliationMutex.withLock { (++ownershipRevision).also { inFlightOwnership += it } }
        var response: List<Purchase>? = null
        var outcome: Boolean?
        try {
            response = queryCurrentPurchases()
        } finally {
            outcome = withContext(NonCancellable) { finishOwnershipQuery(revision, response) }
        }
        return outcome
    }

    private suspend fun finishOwnershipQuery(queryRevision: Long, response: List<Purchase>?): Boolean? =
        reconciliationMutex.withLock {
            inFlightOwnership -= queryRevision
            val current = response?.let { queryRevision to it }
            val newest = listOfNotNull(current, deferredAbsence)
                .maxByOrNull { it.first } ?: return@withLock null
            // A newer absence that still has to wait cannot suppress actionable
            // ownership or pending evidence. Keep it for when newer queries finish.
            val olderWhileWaiting = current?.takeIf {
                it.first < newest.first && inFlightOwnership.any { revision -> revision > newest.first }
            }
            val (revision, purchases) = olderWhileWaiting ?: newest
            deferredAbsence = newest.takeIf { olderWhileWaiting != null }
            if (revision < appliedOwnershipRevision) return@withLock null
            val activePremiumPurchases = purchases.filter { it.isConfirmedPremium() }
            val hasPro = activePremiumPurchases.isNotEmpty()
            val hasPending = purchases.any { it.isPendingPremium() }
            // Defer absence while a newer query is in flight, not after it fails.
            if (!hasPro && inFlightOwnership.any { it > revision }) {
                deferredAbsence = newest
                // Pending is evidence for blocking another checkout, not for revoking Pro.
                if (hasPending) applyCheckoutOwnership(revision, hasPending = true, hasPro = false)
                return@withLock null
            }
            appliedOwnershipRevision = revision
            acknowledgementMutex.withLock {
                val previousTokens = activePurchases.keys.toSet()
                activePurchases.clear()
                activePremiumPurchases.forEach { purchase ->
                    if (purchase.purchaseToken !in previousTokens) deferredAcknowledgements -= purchase.purchaseToken
                    activePurchases[purchase.purchaseToken] = purchase
                    if (purchase.isAcknowledged) acknowledgedTokens += purchase.purchaseToken
                }
            }
            // Entitlement follows Play ownership, not the acknowledgment network response.
            try {
                updateCachedIsPro(hasPro)
            } finally {
                activePremiumPurchases.forEach { acknowledgeIfNeeded(it) }
            }
            applyCheckoutOwnership(revision, hasPending, hasPro)
            // A failed caller remains unverified even if it lets an older result apply.
            hasPro.takeIf { revision == queryRevision }
        }

    // Called with reconciliationMutex held. Older positive snapshots cannot clear
    // pending checkout evidence that was observed by a newer query.
    private suspend fun applyCheckoutOwnership(revision: Long, hasPending: Boolean, hasPro: Boolean) {
        pendingPurchaseMutex.withLock {
            if (revision >= pendingOwnershipRevision) {
                pendingOwnershipRevision = revision
                observedPending.value = hasPending
            }
            if (hasPro) {
                pendingPurchaseResult?.complete(PremiumPurchaseResult.Success)
                pendingPurchaseResult = null
            }
            mutableCheckoutBlocked.value = pendingPurchaseResult != null || observedPending.value
        }
    }

    private suspend fun queryCurrentPurchases(): List<Purchase>? = withTimeoutOrNull(BILLING_REQUEST_MILLIS) {
        suspendCancellableCoroutine { continuation ->
            val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
            billingClient.queryPurchasesAsync(params) { result, purchases ->
                if (continuation.isActive) {
                    continuation.resume(purchases.takeIf { result.responseCode == BillingClient.BillingResponseCode.OK })
                }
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
            val result = if (ensureConnection()) {
                acknowledgementMutex.withLock {
                    if (token in acknowledgedTokens) return true
                    if (activePurchases[token]?.isConfirmedPremium() != true) return false
                }
                withTimeoutOrNull(BILLING_REQUEST_MILLIS) { acknowledgeOnce(token) } ?: run {
                    Log.w("RepBuzzBilling", "Acknowledgment callback timed out; deferring to a fresh ownership check.")
                    return false
                }
            }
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

    private fun Purchase.isPendingPremium(): Boolean =
        purchaseState == Purchase.PurchaseState.PENDING && products.any { it in PaywallPlanDefaults.proProductIds }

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

        withTimeoutOrNull(BILLING_REQUEST_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                billingClient.startConnection(
                    object : BillingClientStateListener {
                        override fun onBillingSetupFinished(billingResult: BillingResult) {
                            if (continuation.isActive) {
                                continuation.resume(billingResult.responseCode == BillingClient.BillingResponseCode.OK)
                            }
                        }

                        override fun onBillingServiceDisconnected() {
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                )
            }
        } ?: false
    }

    private suspend fun clearPendingPurchaseResult(
        deferred: CompletableDeferred<PremiumPurchaseResult>,
    ) {
        pendingPurchaseMutex.withLock {
            if (pendingPurchaseResult === deferred) {
                pendingPurchaseResult = null
                mutableCheckoutBlocked.value = observedPending.value
            }
        }
    }

    private fun mapResponseCode(responseCode: Int): PremiumPurchaseError = when (responseCode) {
        BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> PremiumPurchaseError.ProductUnavailable
        BillingClient.BillingResponseCode.USER_CANCELED -> PremiumPurchaseError.UserCancelled
        else -> PremiumPurchaseError.Unknown
    }

    private suspend fun updateCachedIsPro(isPro: Boolean) {
        val verifiedAt = nowMillis()
        verifiedOwnership.value = isPro to verifiedAt
        try {
            preferences.edit { preferences ->
                preferences[PreferencesKeys.cachedIsPro] = isPro
                preferences[PreferencesKeys.proVerifiedAtMillis] = verifiedAt
            }
        } catch (_: IOException) {
            // In-memory verification remains valid; a fresh query repairs persisted state.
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
    return value.singleOrNull()?.takeIf { it.value > 0 }
}

private val ISO_PERIOD_REGEX = Regex("^P(?:(\\d+)Y)?(?:(\\d+)M)?(?:(\\d+)W)?(?:(\\d+)D)?$")
private const val BILLING_REQUEST_MILLIS = 12_000L
private const val CATALOG_MILLIS = 60_000L
private const val OFFLINE_PRO_MILLIS = 24 * 60 * 60 * 1_000L
