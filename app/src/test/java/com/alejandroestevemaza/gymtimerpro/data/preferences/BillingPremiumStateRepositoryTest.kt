package com.alejandroestevemaza.gymtimerpro.data.preferences

import android.app.Activity
import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseError
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumPurchaseResult
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumRestoreResult
import com.alejandroestevemaza.gymtimerpro.core.model.PremiumCatalogStatus
import com.alejandroestevemaza.gymtimerpro.feature.paywall.model.PaywallPlanDefaults
import com.android.billingclient.api.*
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BillingPremiumStateRepositoryTest {
    private val fixtures = mutableListOf<Fixture>()

    @After
    fun tearDown() = runBlocking {
        fixtures.forEach { it.close() }
    }

    @Test
    fun `failed restore does not infer a result from cached ownership`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        f.client.queryCode = BillingClient.BillingResponseCode.NETWORK_ERROR
        assertTrue(f.repository.restorePurchases() is PremiumRestoreResult.Failure)
        assertTrue(f.repository.isPro.first())
        f.client.queryCode = BillingClient.BillingResponseCode.OK
        f.client.owned = emptyList()
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
        assertFalse(f.repository.isPro.first())
    }

    @Test
    fun `checkout timeout is unresolved and does not launch a duplicate`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.emitOnLaunch = false
        val expected = PremiumPurchaseResult.Failure(PremiumPurchaseError.Reconciling)
        assertEquals(expected, f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        assertEquals(expected, f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        assertEquals(1, f.client.launchCount)
        f.client.owned = listOf(purchase())
        f.client.emit(f.client.owned)
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `checkout completes despite cache write failure`() = runBlocking {
        val f = fixture(failCacheWrites = true)
        f.idle()
        f.client.owned = listOf(purchase())
        assertEquals(PremiumPurchaseResult.Success,
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `paid callback completes while a foreground ownership query is held`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.owned = listOf(purchase())
        f.client.holdOwnershipQueries = true
        val refresh = launch { f.repository.refresh() }
        try {
            withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
            assertEquals(PremiumPurchaseResult.Success,
                f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
            f.nextAcknowledgment()
            assertTrue(f.repository.isPro.first())
        } finally {
            f.client.holdOwnershipQueries = false
            refresh.cancelAndJoin()
        }
    }

    @Test
    fun `ownership cache write failure does not suppress a healthy catalog`() = runBlocking {
        val f = fixture(failCacheWrites = true)
        f.idle()
        assertTrue(PaywallPlanDefaults.yearlyProductId in f.repository.productsById.value)
    }

    @Test
    fun `confirmed token rediscovered after verified absence gets acknowledged`() = runBlocking {
        val paid = purchase()
        val f = fixture(listOf(paid), listOf(BillingClient.BillingResponseCode.NETWORK_ERROR))
        assertEquals(2_000L, f.nextDelay())
        f.client.owned = emptyList()
        f.repository.refresh()
        assertFalse(f.repository.isPro.first())
        f.releaseRetry()
        f.idle()
        assertEquals(listOf(paid.purchaseToken), f.client.tokens.toList())
        f.client.owned = listOf(paid)
        f.client.emit(f.client.owned)
        f.idle()
        assertEquals(List(2) { paid.purchaseToken }, f.client.tokens.toList())
    }

    @Test
    fun `item not owned retries after confirmed ownership despite cache write failure`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.ITEM_NOT_OWNED),
            failCacheWrites = true)
        assertEquals(2_000L, f.nextDelay())
        f.releaseRetry()
        f.idle()
        assertEquals(2, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `catalog distinguishes partial error empty and recovered plans`() = runBlocking {
        val f = fixture()
        f.idle()
        assertEquals(PremiumCatalogStatus.Partial, f.repository.catalogStatus.value)
        f.client.catalogCode = BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE
        f.repository.refresh()
        assertEquals(PremiumCatalogStatus.ConnectionError, f.repository.catalogStatus.value)
        assertTrue(f.repository.productsById.value.isEmpty())
        f.client.catalogCode = BillingClient.BillingResponseCode.OK
        f.client.planIds = emptyList()
        f.repository.refresh()
        assertEquals(PremiumCatalogStatus.Unavailable, f.repository.catalogStatus.value)
        f.client.planIds = listOf("premium-monthly", "premium-yearly")
        f.repository.refresh()
        assertEquals(PremiumCatalogStatus.Available, f.repository.catalogStatus.value)
        assertEquals(setOf(PaywallPlanDefaults.monthlyProductId, PaywallPlanDefaults.yearlyProductId),
            f.repository.productsById.value.keys)
    }

    @Test
    fun `checkout refuses changed offer terms and supports switching to the other plan`() = runBlocking {
        val f = fixture()
        f.idle()
        val annual = f.repository.productsById.value.getValue(PaywallPlanDefaults.yearlyProductId)
        f.client.planIds = listOf("premium-monthly", "premium-yearly")
        f.client.catalogTokenSuffix = "-updated"
        f.repository.refresh()
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.ProductUnavailable),
            f.repository.purchase(Activity(), annual.id, annual))
        assertEquals(0, f.client.launchCount)
        val monthly = f.repository.productsById.value.getValue(PaywallPlanDefaults.monthlyProductId)
        f.client.owned = listOf(purchase())
        assertEquals(PremiumPurchaseResult.Success, f.repository.purchase(Activity(), monthly.id, monthly))
        assertEquals(1, f.client.launchCount)
    }

    @Test
    fun `cancel and declined flow end without buying or blocking the next attempt`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.listenerCode = BillingClient.BillingResponseCode.USER_CANCELED
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.UserCancelled),
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        f.client.listenerCode = BillingClient.BillingResponseCode.ERROR
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Unknown),
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        assertFalse(f.repository.checkoutBlocked.value)
        assertFalse(f.repository.isPro.first())
        assertEquals(2, f.client.launchCount)
        assertTrue(f.client.tokens.isEmpty())
    }

    @Test
    fun `already owned rejection does not strand checkout after restore verifies absence`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.launchCode = BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED
        f.client.queryCode = BillingClient.BillingResponseCode.NETWORK_ERROR
        assertTrue(f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId) is PremiumPurchaseResult.Failure)
        f.client.queryCode = BillingClient.BillingResponseCode.OK
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
        assertFalse(f.repository.checkoutBlocked.value)
        f.client.launchCode = BillingClient.BillingResponseCode.OK
        f.client.owned = listOf(purchase())
        assertEquals(PremiumPurchaseResult.Success,
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        assertEquals(2, f.client.launchCount)
    }

    @Test
    fun `revalidating an expired cache retains Pro while Play still confirms ownership`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        assertTrue(f.repository.isPro.first())
        f.now += 24 * 60 * 60 * 1_000L
        assertTrue(f.repository.isPro.first())
        f.client.owned = emptyList()
        f.now += 24 * 60 * 60 * 1_000L
        assertFalse(f.repository.isPro.first())
    }

    @Test
    fun `an unresolved pending transaction is never acknowledged or relaunched`() = runBlocking {
        val f = fixture(listOf(purchase(pending = true)))
        f.idle()
        assertTrue(f.repository.checkoutBlocked.value)
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending),
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        assertEquals(0, f.client.launchCount)
        assertTrue(f.client.tokens.isEmpty())
        f.client.owned = emptyList()
        f.repository.refresh()
        assertFalse(f.repository.checkoutBlocked.value)
    }

    @Test
    fun `older empty ownership cannot unlock checkout after a pending callback`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.holdOwnershipQueries = true
        val refresh = launch { f.repository.refresh() }
        try {
            val older = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
            f.client.owned = listOf(purchase(pending = true))
            assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending),
                f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
            older.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), emptyList())
            refresh.join()
            assertTrue(f.repository.checkoutBlocked.value)
            assertFalse(f.repository.isPro.first())
            assertTrue(f.client.tokens.isEmpty())
        } finally {
            refresh.cancelAndJoin()
        }
    }

    @Test
    fun `pending observed while checkout reloads its catalog prevents launch`() = runBlocking {
        val f = fixture()
        f.idle()
        f.now += 60_001
        f.client.holdProductQueries = true
        val checkout = async { f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId) }
        val catalog = withTimeout(3_000) { f.client.heldProductQueries.receive() }
        f.client.owned = listOf(purchase(pending = true))
        f.client.emit(f.client.owned)
        withTimeout(3_000) { f.repository.checkoutBlocked.first { it } }
        f.client.holdProductQueries = false
        f.client.completeProductQuery(catalog)
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending), checkout.await())
        assertEquals(0, f.client.launchCount)
    }

    @Test
    fun `a newer failed ownership query cannot discard an older successful restore`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.holdOwnershipQueries = true
        val restore = async { f.repository.restorePurchases() }
        val older = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val refresh = launch { f.repository.refresh() }
        val newer = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        newer.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.NETWORK_ERROR), emptyList())
        refresh.join()
        older.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), listOf(purchase(acknowledged = true)))
        assertEquals(PremiumRestoreResult.Restored, restore.await())
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `older empty response cannot remove Pro before the newer query confirms ownership`() = runBlocking {
        assertOlderEmptyDoesNotClearPro(
            latest = listOf(purchase(token = "renewed", acknowledged = false)),
            expectsPro = true,
            expectsPending = false,
        )
    }

    @Test
    fun `newest verified empty response revokes Pro after ignoring the older empty response`() = runBlocking {
        assertOlderEmptyDoesNotClearPro(latest = emptyList(), expectsPro = false, expectsPending = false)
    }

    @Test
    fun `newest pending purchase removes stale Pro without acknowledging or relaunching`() = runBlocking {
        assertOlderEmptyDoesNotClearPro(
            latest = listOf(purchase(token = "pending", pending = true)),
            expectsPro = false,
            expectsPending = true,
        )
    }

    @Test
    fun `pending ownership still blocks checkout when a newer query fails`() = runBlocking {
        assertPendingSurvivesFailedRefresh(failFirst = false)
        assertPendingSurvivesFailedRefresh(failFirst = true)
    }

    @Test
    fun `verified absence takes effect after a newer query fails`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true), purchase(token = "pending", pending = true)))
        f.idle()
        f.client.holdOwnershipQueries = true
        val restore = async { f.repository.restorePurchases() }
        val older = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val refresh = launch { f.repository.refresh() }
        val newer = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        older.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), emptyList())
        withTimeout(3_000) { restore.await() }
        assertEquals(true to true, f.repository.isPro.first() to f.repository.checkoutBlocked.value)
        newer.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.NETWORK_ERROR), emptyList())
        withTimeout(3_000) { refresh.join() }
        assertEquals(false to false, f.repository.isPro.first() to f.repository.checkoutBlocked.value)
        assertTrue(f.client.tokens.isEmpty())
    }

    @Test
    fun `three overlapping queries preserve confirmed ownership while absence is deferred`() = runBlocking {
        assertEvidenceSurvivesDeferredAbsence(pending = false)
    }

    @Test
    fun `three overlapping queries preserve pending checkout evidence while absence is deferred`() = runBlocking {
        assertEvidenceSurvivesDeferredAbsence(pending = true)
    }

    private suspend fun assertEvidenceSurvivesDeferredAbsence(pending: Boolean) = coroutineScope {
        val f = fixture()
        f.idle()
        f.client.holdOwnershipQueries = true
        val oldest = async { f.repository.restorePurchases() }
        val oldestCallback = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val middle = async { f.repository.restorePurchases() }
        val middleCallback = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val newest = launch { f.repository.refresh() }
        val newestCallback = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val unverified = PremiumRestoreResult.Failure(PremiumPurchaseError.ConnectionUnavailable)

        middleCallback.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), emptyList())
        assertEquals(unverified, withTimeout(3_000) { middle.await() })
        oldestCallback.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK),
            listOf(purchase(token = "token", pending = pending)))
        val oldestResult = withTimeout(3_000) { oldest.await() }

        assertTrue(newest.isActive)
        assertEquals(!pending, f.repository.isPro.first())
        assertEquals(pending, f.repository.checkoutBlocked.value)
        assertEquals(if (pending) unverified else PremiumRestoreResult.Restored, oldestResult)
        f.idle()
        assertEquals(if (pending) emptyList<String>() else listOf("token"), f.client.tokens.toList())

        newestCallback.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.NETWORK_ERROR), emptyList())
        withTimeout(3_000) { newest.join() }
        assertFalse(f.repository.isPro.first())
        assertFalse(f.repository.checkoutBlocked.value)
    }

    private suspend fun assertPendingSurvivesFailedRefresh(failFirst: Boolean) = coroutineScope {
        val f = fixture()
        f.idle()
        val pending = listOf(purchase(pending = true))
        f.client.holdOwnershipQueries = true
        val restore = async { f.repository.restorePurchases() }
        val older = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val refresh = launch { f.repository.refresh() }
        val newer = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }

        suspend fun failRefresh() {
            newer.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.NETWORK_ERROR), emptyList())
            withTimeout(3_000) { refresh.join() }
        }
        if (failFirst) failRefresh()
        older.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), pending)
        withTimeout(3_000) { restore.await() }
        if (!failFirst) failRefresh()

        f.client.holdOwnershipQueries = false
        f.client.queryCode = BillingClient.BillingResponseCode.NETWORK_ERROR
        f.client.launchCode = BillingClient.BillingResponseCode.ITEM_UNAVAILABLE
        val checkout = f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId)
        assertEquals(0, f.client.launchCount)
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending), checkout)
        assertFalse(f.repository.isPro.first())
        assertTrue(f.client.tokens.isEmpty())
        f.client.queryCode = BillingClient.BillingResponseCode.OK
        f.client.owned = emptyList()
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
        assertFalse(f.repository.checkoutBlocked.value)
    }

    private suspend fun assertOlderEmptyDoesNotClearPro(
        latest: List<Purchase>,
        expectsPro: Boolean,
        expectsPending: Boolean,
    ) = coroutineScope {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        f.client.holdOwnershipQueries = true
        val older = async { f.repository.restorePurchases() }
        val olderCallback = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }
        val latestRefresh = launch { f.repository.refresh() }
        val latestCallback = withTimeout(3_000) { f.client.heldOwnershipQueries.receive() }

        olderCallback.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), emptyList())
        val olderResult = withTimeout(3_000) { older.await() }
        assertTrue("A superseded empty result must not remove verified Pro", f.repository.isPro.first())
        assertTrue("A superseded empty result must not report verified absence", olderResult is PremiumRestoreResult.Failure)
        assertTrue(latestRefresh.isActive)

        f.client.owned = latest
        f.client.holdOwnershipQueries = false
        latestCallback.onQueryPurchasesResponse(result(BillingClient.BillingResponseCode.OK), latest)
        latestRefresh.join()
        f.idle()
        assertEquals(expectsPro, f.repository.isPro.first())
        assertEquals(expectsPending, f.repository.checkoutBlocked.value)
        assertEquals(if (expectsPro) listOf("renewed") else emptyList<String>(), f.client.tokens.toList())
    }

    @Test
    fun `missing acknowledgment callback defers only until the next fresh ownership check`() = runBlocking {
        val f = fixture(listOf(purchase()), holdAcknowledgments = true)
        f.nextAcknowledgment()
        f.idle(timeoutMillis = 15_000)
        assertEquals(1, f.client.tokens.size)
        assertEquals(PremiumRestoreResult.Restored, f.repository.restorePurchases())
        f.nextAcknowledgment()
        f.client.completeHeld()
        f.idle()
        assertEquals(2, f.client.tokens.size)
    }

    @Test
    fun `offline cache expires and owning account or renewal can restore independently`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        f.client.queryCode = BillingClient.BillingResponseCode.NETWORK_ERROR
        f.now += 24 * 60 * 60 * 1_000L
        assertFalse(f.repository.isPro.first())
        f.restart()
        f.client.owned = emptyList()
        f.repository.refresh()
        assertFalse(f.repository.isPro.first())
        f.client.owned = listOf(purchase(token = "renewed", acknowledged = true))
        f.repository.refresh()
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `confirmed new purchase grants Pro and acknowledges successfully`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.owned = listOf(purchase())
        assertEquals(PremiumPurchaseResult.Success,
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.delays.tryReceive().isFailure)
    }

    @Test
    fun `already acknowledged purchases restore without acknowledgment`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        assertEquals(PremiumRestoreResult.Restored, f.repository.restorePurchases())
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertTrue(f.client.tokens.isEmpty())
    }

    @Test
    fun `pending and unrelated products never grant Pro or acknowledge`() = runBlocking {
        val f = fixture(listOf(purchase(pending = true), purchase(product = "unrelated")))
        f.idle()
        f.client.emit(f.client.owned)
        f.idle()
        assertFalse(f.repository.isPro.first())
        assertTrue(f.client.tokens.isEmpty())
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
    }

    @Test
    fun `pending purchase callback reports pending rather than success`() = runBlocking {
        val f = fixture()
        f.idle()
        f.client.owned = listOf(purchase(pending = true))
        assertEquals(PremiumPurchaseResult.Failure(PremiumPurchaseError.Pending),
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        f.idle()
        assertFalse(f.repository.isPro.first())
        assertTrue(f.client.tokens.isEmpty())
    }

    @Test
    fun `pending purchase is processed only after Play confirms it`() = runBlocking {
        val f = fixture(listOf(purchase(pending = true)))
        f.idle()
        assertFalse(f.repository.isPro.first())
        f.client.owned = listOf(purchase())
        f.repository.refresh()
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `purchase success does not wait for acknowledgment network completion`() = runBlocking {
        val f = fixture(holdAcknowledgments = true)
        f.idle()
        f.client.owned = listOf(purchase())
        val outcome = withTimeout(3_000) {
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId)
        }
        assertEquals(PremiumPurchaseResult.Success, outcome)
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
        f.client.completeHeld()
        f.idle()
    }

    @Test
    fun `empty purchase tokens are not treated as valid purchases`() = runBlocking {
        val f = fixture(listOf(purchase(token = "")))
        f.idle()
        assertFalse(f.repository.isPro.first())
        assertTrue(f.client.tokens.isEmpty())
    }

    @Test
    fun `temporary errors use bounded exponential backoff then succeed`() = runBlocking {
        for (code in listOf(
            BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
            BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
            BillingClient.BillingResponseCode.NETWORK_ERROR,
            BillingClient.BillingResponseCode.ERROR,
        )) {
            val f = fixture(listOf(purchase()), listOf(code, code, BillingClient.BillingResponseCode.OK))
            assertEquals(2_000L, f.nextDelay())
            assertTrue(f.repository.isPro.first())
            f.releaseRetry()
            assertEquals(4_000L, f.nextDelay())
            assertEquals(2, f.client.tokens.size)
            f.releaseRetry()
            f.idle()
            assertEquals(3, f.client.tokens.size)
            assertTrue(f.repository.isPro.first())
        }
    }

    @Test
    fun `nonrecoverable acknowledgment error stops retrying without revoking confirmed Pro`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.DEVELOPER_ERROR))
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.delays.tryReceive().isFailure)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `automatic purchase reconciliation does not restart a terminal failure`() = runBlocking {
        val f = fixture(codes = listOf(BillingClient.BillingResponseCode.DEVELOPER_ERROR))
        f.idle()
        f.client.owned = listOf(purchase())
        assertEquals(PremiumPurchaseResult.Success,
            f.repository.purchase(Activity(), PaywallPlanDefaults.yearlyProductId))
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `connection recovery uses the same bounded retry budget without losing Pro`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED))
        assertEquals(2_000L, f.nextDelay())
        f.client.ready = false
        f.client.connectionCode = BillingClient.BillingResponseCode.SERVICE_DISCONNECTED
        f.releaseRetry()
        assertEquals(4_000L, f.nextDelay())
        assertTrue(f.repository.isPro.first())
        f.client.connectionCode = BillingClient.BillingResponseCode.OK
        f.releaseRetry()
        f.idle()
        assertEquals(2, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `exhausted retries can resume on a later refresh`() = runBlocking {
        val f = fixture(listOf(purchase()), List(3) { BillingClient.BillingResponseCode.NETWORK_ERROR })
        assertEquals(2_000L, f.nextDelay())
        f.releaseRetry()
        assertEquals(4_000L, f.nextDelay())
        f.releaseRetry()
        f.idle()
        assertEquals(3, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
        f.repository.refresh()
        f.idle()
        assertEquals(4, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `successful tokens are not acknowledged again from stale purchase snapshots`() = runBlocking {
        val f = fixture(listOf(purchase()))
        f.idle()
        repeat(3) { f.repository.refresh() }
        f.client.emit(f.client.owned)
        f.idle()
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `overlapping refresh restore and callbacks share one acknowledgment`() = runBlocking {
        val f = fixture(listOf(purchase()), holdAcknowledgments = true)
        f.nextAcknowledgment()
        withTimeout(3_000) { f.repository.isPro.first { it } }
        coroutineScope {
            awaitAll(async { f.repository.refresh() }, async { f.repository.restorePurchases() })
        }
        f.client.emit(f.client.owned)
        assertEquals(1, f.client.tokens.size)
        f.client.completeHeld()
        f.idle()
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `new repository rediscovers unacknowledged purchase after process cancellation`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.NETWORK_ERROR))
        f.nextDelay()
        assertTrue(f.repository.isPro.first())
        f.restart()
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `authoritative empty query revokes Pro and stops obsolete retries`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.NETWORK_ERROR))
        f.nextDelay()
        f.client.owned = emptyList()
        f.repository.refresh()
        assertFalse(f.repository.isPro.first())
        f.releaseRetry()
        f.idle()
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `cancelled but still active subscription retains Pro until Play removes it`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true, autoRenewing = false)))
        f.idle()
        assertTrue(f.repository.isPro.first())
        f.client.owned = emptyList()
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
        assertFalse(f.repository.isPro.first())
    }

    @Test
    fun `query or connection failure does not clear existing Pro`() = runBlocking {
        val f = fixture(listOf(purchase(acknowledged = true)))
        f.idle()
        f.client.queryCode = BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE
        f.repository.refresh()
        assertTrue(f.repository.isPro.first())
        f.client.ready = false
        f.client.connectionCode = BillingClient.BillingResponseCode.SERVICE_DISCONNECTED
        f.repository.refresh()
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `item not owned refreshes ownership rather than retrying a revoked token`() = runBlocking {
        val f = fixture(listOf(purchase()), holdAcknowledgments = true)
        f.nextAcknowledgment()
        f.client.owned = emptyList()
        f.client.completeHeld(BillingClient.BillingResponseCode.ITEM_NOT_OWNED)
        f.idle()
        assertFalse(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `item not owned can recover after a fresh ownership query`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.ITEM_NOT_OWNED))
        assertEquals(2_000L, f.nextDelay())
        f.releaseRetry()
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(2, f.client.tokens.size)
    }

    @Test
    fun `ownership query failure defers acknowledgment without losing cached Pro`() = runBlocking {
        val f = fixture(listOf(purchase()), holdAcknowledgments = true)
        f.nextAcknowledgment()
        f.client.queryCode = BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE
        f.client.completeHeld(BillingClient.BillingResponseCode.ITEM_NOT_OWNED)
        f.idle()
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.delays.tryReceive().isFailure)
    }

    @Test
    fun `ownership restoration does not depend on product catalog callbacks`() = runBlocking {
        val f = fixture(listOf(purchase()), holdProductQueries = true)
        withTimeout(3_000) { f.repository.isPro.first { it } }
        assertEquals(PremiumRestoreResult.Restored,
            withTimeout(3_000) { f.repository.restorePurchases() })
        assertTrue(f.repository.isPro.first())
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `external acknowledgment cancels waiting retry despite stale snapshot`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.NETWORK_ERROR))
        assertEquals(2_000L, f.nextDelay())
        f.client.owned = listOf(purchase(acknowledged = true))
        assertEquals(PremiumRestoreResult.Restored, f.repository.restorePurchases())
        f.client.owned = listOf(purchase())
        f.repository.refresh()
        f.releaseRetry()
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `pending replacement cancels waiting retry and cached entitlement`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.NETWORK_ERROR))
        f.nextDelay()
        f.client.owned = listOf(purchase(pending = true))
        assertEquals(PremiumRestoreResult.NothingToRestore, f.repository.restorePurchases())
        f.releaseRetry()
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertFalse(f.repository.isPro.first())
    }

    @Test
    fun `parallel entries never overlap a slow SDK acknowledgment`() = runBlocking {
        val f = fixture(listOf(purchase()), holdAcknowledgments = true)
        f.nextAcknowledgment()
        withTimeout(3_000) { f.repository.isPro.first { it } }
        coroutineScope {
            (1..24).map { index -> async(Dispatchers.Default) {
                if (index % 2 == 0) f.repository.refresh() else f.repository.restorePurchases()
                f.client.emit(f.client.owned)
            } }.awaitAll()
        }
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.delays.tryReceive().isFailure)
        f.client.completeHeld()
        f.idle()
        f.repository.refresh()
        f.idle()
        assertEquals(1, f.client.tokens.size)
    }

    @Test
    fun `terminal failure defers callbacks but public restore permits recovery`() = runBlocking {
        val f = fixture(listOf(purchase()), listOf(BillingClient.BillingResponseCode.DEVELOPER_ERROR))
        f.idle()
        repeat(8) { f.client.emit(f.client.owned) }
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
        assertEquals(PremiumRestoreResult.Restored, f.repository.restorePurchases())
        f.idle()
        assertEquals(2, f.client.tokens.size)
        assertTrue(f.delays.tryReceive().isFailure)
    }

    @Test
    fun `purchase callback acknowledges even when cache persistence fails`() = runBlocking {
        val f = fixture(failCacheWrites = true)
        f.idle()
        f.client.owned = listOf(purchase())
        f.client.emit(f.client.owned)
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `restore and restart acknowledge even when cache persistence fails`() = runBlocking {
        val f = fixture(failCacheWrites = true)
        f.idle()
        f.client.owned = listOf(purchase())
        assertEquals(PremiumRestoreResult.Restored, f.repository.restorePurchases())
        f.idle()
        assertEquals(1, f.client.tokens.size)
        f.restart()
        f.idle()
        assertEquals(1, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    @Test
    fun `acknowledgment retries survive cache persistence failure`() = runBlocking {
        val f = fixture(
            listOf(purchase()),
            listOf(BillingClient.BillingResponseCode.NETWORK_ERROR, BillingClient.BillingResponseCode.NETWORK_ERROR),
            failCacheWrites = true,
        )
        assertEquals(2_000L, f.nextDelay())
        f.releaseRetry()
        assertEquals(4_000L, f.nextDelay())
        f.releaseRetry()
        f.idle()
        assertEquals(3, f.client.tokens.size)
        assertTrue(f.repository.isPro.first())
    }

    private fun fixture(
        owned: List<Purchase> = emptyList(),
        codes: List<Int> = emptyList(),
        holdAcknowledgments: Boolean = false,
        holdProductQueries: Boolean = false,
        failCacheWrites: Boolean = false,
    ) = Fixture(owned, codes, holdAcknowledgments, holdProductQueries, failCacheWrites).also { fixtures += it }
}

private class Fixture(
    owned: List<Purchase>,
    codes: List<Int>,
    holdAcknowledgments: Boolean,
    holdProductQueries: Boolean,
    failCacheWrites: Boolean,
) {
    private val directory = Files.createTempDirectory("repbuzz-billing-test-").toFile()
    private val storeJob = SupervisorJob()
    private val backingStore = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(storeJob + Dispatchers.IO),
        produceFile = { directory.resolve("test.preferences_pb") },
    )
    private val store = object : DataStore<Preferences> {
        override val data = backingStore.data
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            if (failCacheWrites) throw IOException("Synthetic cache write failure")
            return backingStore.updateData(transform)
        }
    }
    val storageFailures = Channel<Throwable>(Channel.UNLIMITED)
    private val exceptionHandler = CoroutineExceptionHandler { _, failure ->
        if (failure is IOException) storageFailures.trySend(failure) else throw failure
    }
    private var job = SupervisorJob()
    private var scope = CoroutineScope(job + Dispatchers.Unconfined + exceptionHandler)
    val delays = Channel<Long>(Channel.UNLIMITED)
    private val retryGate = Channel<Unit>(Channel.UNLIMITED)
    var client = ScriptedBillingClient(owned, codes, holdAcknowledgments).also {
        it.holdProductQueries = holdProductQueries
    }
        private set
    var now = 1_800_000_000_000L
    var repository = createRepository()
        private set

    private fun createRepository() = BillingPremiumStateRepository(
        RuntimeEnvironment.getApplication(), scope, store,
        { _, listener -> client.also { it.listener = listener } },
        { milliseconds -> delays.send(milliseconds); retryGate.receive() },
        checkoutTimeoutMillis = 250,
        nowMillis = { now },
    )

    suspend fun idle(timeoutMillis: Long = 3_000) = withTimeout(timeoutMillis) {
        while (job.children.any()) job.children.toList().forEach { it.join() }
    }

    suspend fun nextDelay() = withTimeout(3_000) { delays.receive() }
    suspend fun nextAcknowledgment() = withTimeout(3_000) { client.attempts.receive() }
    suspend fun releaseRetry() = retryGate.send(Unit)

    suspend fun restart() {
        job.cancelAndJoin()
        client = ScriptedBillingClient(client.owned)
        job = SupervisorJob()
        scope = CoroutineScope(job + Dispatchers.Unconfined + exceptionHandler)
        repository = createRepository()
    }

    suspend fun close() {
        job.cancelAndJoin()
        storeJob.cancelAndJoin()
        directory.deleteRecursively()
    }
}

private class ScriptedBillingClient(
    var owned: List<Purchase> = emptyList(),
    codes: List<Int> = emptyList(),
    private val holdAcknowledgments: Boolean = false,
) : BillingClient() {
    lateinit var listener: PurchasesUpdatedListener
    val tokens = CopyOnWriteArrayList<String>()
    val attempts = Channel<String>(Channel.UNLIMITED)
    private val responses = ArrayDeque(codes)
    private val held = CopyOnWriteArrayList<AcknowledgePurchaseResponseListener>()
    var ready = true
    var connectionCode = BillingResponseCode.OK
    var queryCode = BillingResponseCode.OK
    var holdProductQueries = false
    val heldProductQueries = Channel<ProductDetailsResponseListener>(Channel.UNLIMITED)
    var catalogCode = BillingResponseCode.OK
    var planIds = listOf("premium-yearly")
    var catalogTokenSuffix = ""
    var listenerCode = BillingResponseCode.OK
    var launchCode = BillingResponseCode.OK
    @Volatile var holdOwnershipQueries = false
    val heldOwnershipQueries = Channel<PurchasesResponseListener>(Channel.UNLIMITED)
    var emitOnLaunch = true
    var launchCount = 0

    override fun acknowledgePurchase(params: AcknowledgePurchaseParams, listener: AcknowledgePurchaseResponseListener) {
        tokens += params.purchaseToken
        if (holdAcknowledgments) held += listener
        attempts.trySend(params.purchaseToken)
        if (!holdAcknowledgments) listener.onAcknowledgePurchaseResponse(result(responses.removeFirstOrNull() ?: BillingResponseCode.OK))
    }

    fun completeHeld(code: Int = BillingResponseCode.OK) {
        held.toList().forEach { it.onAcknowledgePurchaseResponse(result(code)) }
        held.clear()
    }

    fun emit(purchases: List<Purchase>) = listener.onPurchasesUpdated(result(BillingResponseCode.OK), purchases)
    override fun queryPurchasesAsync(params: QueryPurchasesParams, listener: PurchasesResponseListener) {
        if (holdOwnershipQueries) heldOwnershipQueries.trySend(listener)
        else listener.onQueryPurchasesResponse(result(queryCode), owned)
    }

    override fun queryProductDetailsAsync(params: QueryProductDetailsParams, listener: ProductDetailsResponseListener) {
        if (holdProductQueries) heldProductQueries.trySend(listener)
        else completeProductQuery(listener)
    }

    fun completeProductQuery(listener: ProductDetailsResponseListener) {
        val offers = planIds.joinToString { id ->
            val period = if (id == "premium-yearly") "P1Y" else "P1M"
            """{"basePlanId":"$id","offerIdToken":"$id$catalogTokenSuffix","offerTags":[],"pricingPhases":[{"billingPeriod":"$period","priceAmountMicros":9990000,"formattedPrice":"9.99","priceCurrencyCode":"USD","recurrenceMode":1,"billingCycleCount":0}]}"""
        }
        val json = """{"productId":"premium","type":"subs","title":"Pro","name":"Pro","description":"Pro","subscriptionOfferDetails":[$offers]}"""
        val product = ProductDetails::class.java.getDeclaredConstructor(String::class.java)
            .apply { isAccessible = true }.newInstance(json)
        listener.onProductDetailsResponse(result(catalogCode), QueryProductDetailsResult.create(listOf(product), emptyList()))
    }

    override fun isReady() = ready
    override fun getConnectionState() = if (ready) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED
    override fun startConnection(listener: BillingClientStateListener) {
        ready = connectionCode == BillingResponseCode.OK
        listener.onBillingSetupFinished(result(connectionCode))
    }

    override fun launchBillingFlow(activity: Activity, params: BillingFlowParams): BillingResult {
        launchCount++
        if (launchCode != BillingResponseCode.OK) return result(launchCode)
        if (emitOnLaunch) listener.onPurchasesUpdated(result(listenerCode), owned)
        return result(BillingResponseCode.OK)
    }

    override fun endConnection() { ready = false }
    override fun isFeatureSupported(feature: String) = result(BillingResponseCode.OK)
    override fun consumeAsync(params: ConsumeParams, listener: ConsumeResponseListener) = error("Not used")
    override fun showInAppMessages(activity: Activity, params: InAppMessageParams, listener: InAppMessageResponseListener): BillingResult = error("Not used")
    override fun getBillingConfigAsync(params: GetBillingConfigParams, listener: BillingConfigResponseListener) = error("Not used")
    override fun showAlternativeBillingOnlyInformationDialog(activity: Activity, listener: AlternativeBillingOnlyInformationDialogListener): BillingResult = error("Not used")
    override fun showExternalOfferInformationDialog(activity: Activity, listener: ExternalOfferInformationDialogListener): BillingResult = error("Not used")
    override fun createAlternativeBillingOnlyReportingDetailsAsync(listener: AlternativeBillingOnlyReportingDetailsListener) = error("Not used")
    override fun createExternalOfferReportingDetailsAsync(listener: ExternalOfferReportingDetailsListener) = error("Not used")
    override fun isAlternativeBillingOnlyAvailableAsync(listener: AlternativeBillingOnlyAvailabilityListener) = error("Not used")
    override fun isExternalOfferAvailableAsync(listener: ExternalOfferAvailabilityListener) = error("Not used")
    override fun createBillingProgramReportingDetailsAsync(params: BillingProgramReportingDetailsParams, listener: BillingProgramReportingDetailsListener) = error("Not used")
    override fun isBillingProgramAvailableAsync(program: Int, listener: BillingProgramAvailabilityListener) = error("Not used")
    override fun launchExternalLink(activity: Activity, params: LaunchExternalLinkParams, listener: LaunchExternalLinkResponseListener) = error("Not used")
}

private fun result(code: Int) = BillingResult.newBuilder().setResponseCode(code).build()

private fun purchase(
    token: String = "synthetic-token",
    acknowledged: Boolean = false,
    pending: Boolean = false,
    product: String = "premium",
    autoRenewing: Boolean = true,
) = Purchase(
    """{"productId":"$product","purchaseToken":"$token","purchaseState":${if (pending) 4 else 0},"acknowledged":$acknowledged,"autoRenewing":$autoRenewing}""",
    "synthetic-signature",
)
