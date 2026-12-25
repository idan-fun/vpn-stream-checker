package com.streamchecker.vpn.billing

import android.app.Activity
import android.content.Context
import android.util.Log
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.streamchecker.vpn.storage.PrefsStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

data class TipBillingUiState(
    val isLoading: Boolean = false,
    val isPlayAvailable: Boolean = false,
    val tiers: List<TipTierDisplay> = TipCatalog.buildTierRows(emptyMap()),
    val statusMessage: String? = null,
    val tipsSentCount: Int = 0
) {
    val hasAnyPurchasableTier: Boolean
        get() = tiers.any { it.isAvailable }
}

sealed class TipBillingEvent {
    data class ThankYou(val tierTitle: String, val totalTipsSent: Int) : TipBillingEvent()
    data object Pending : TipBillingEvent()
    data object Canceled : TipBillingEvent()
    data class Error(val message: String) : TipBillingEvent()
}

/**
 * Manages optional consumable "Buy Me a Coffee" in-app tips via Google Play Billing Library 9.
 * All tips are strictly voluntary and do not gate or unlock any app functionality.
 */
class TipBillingManager(
    context: Context,
    private val prefs: PrefsStore
) : PurchasesUpdatedListener {

    private val appContext = context.applicationContext

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    private val isConnecting = AtomicBoolean(false)
    private val productDetailsById = mutableMapOf<String, ProductDetails>()
    private val consumingTokens = mutableSetOf<String>()
    private val completedTokens = mutableSetOf<String>()

    private val _uiState = MutableStateFlow(
        TipBillingUiState(
            isLoading = false,
            tiers = TipCatalog.buildTierRows(emptyMap()),
            tipsSentCount = prefs.tipsSentCount
        )
    )
    val uiState: StateFlow<TipBillingUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<TipBillingEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<TipBillingEvent> = _events.asSharedFlow()

    fun connectAndRefresh() {
        _uiState.update { it.copy(tipsSentCount = prefs.tipsSentCount) }
        if (billingClient.isReady) {
            queryTipProducts()
            queryAndConsumePendingTips()
            return
        }
        if (!isConnecting.compareAndSet(false, true)) {
            return
        }
        _uiState.update { it.copy(isLoading = true, statusMessage = "Connecting to Google Play...") }
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                isConnecting.set(false)
                if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    _uiState.update { it.copy(isPlayAvailable = true, statusMessage = null) }
                    queryTipProducts()
                    queryAndConsumePendingTips()
                } else {
                    val friendly = TipCatalog.formatFriendlyBillingError(
                        billingResult.responseCode,
                        billingResult.debugMessage
                    )
                    Log.w(TAG, "Billing setup failed (${billingResult.responseCode}): ${billingResult.debugMessage}")
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPlayAvailable = false,
                            statusMessage = friendly
                        )
                    }
                }
            }

            override fun onBillingServiceDisconnected() {
                isConnecting.set(false)
                // Auto service reconnection is enabled; update UI awareness only.
                Log.i(TAG, "Google Play Billing service disconnected; auto-reconnect will resume on next call.")
            }
        })
    }

    fun onResume() {
        _uiState.update { it.copy(tipsSentCount = prefs.tipsSentCount) }
        if (billingClient.isReady) {
            queryAndConsumePendingTips()
        }
    }

    fun destroy() {
        try {
            billingClient.endConnection()
        } catch (e: Exception) {
            Log.w(TAG, "Error ending BillingClient connection", e)
        }
    }

    fun launchTipPurchase(activity: Activity, productId: String) {
        val details = synchronized(productDetailsById) { productDetailsById[productId] }
        if (details == null) {
            _events.tryEmit(
                TipBillingEvent.Error("Tip option isn't loaded from Google Play yet. Tap Retry to refresh.")
            )
            connectAndRefresh()
            return
        }

        val offer = primaryOfferFor(details)
        val paramsBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
        val offerToken = offer?.offerToken
        if (!offerToken.isNullOrBlank()) {
            paramsBuilder.setOfferToken(offerToken)
        }

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(paramsBuilder.build()))
            .build()

        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK &&
            result.responseCode != BillingClient.BillingResponseCode.USER_CANCELED
        ) {
            val friendly = TipCatalog.formatFriendlyBillingError(result.responseCode, result.debugMessage)
            _events.tryEmit(TipBillingEvent.Error(friendly))
        }
    }

    private fun queryTipProducts() {
        _uiState.update { it.copy(isLoading = true, statusMessage = "Loading tip options from Google Play...") }

        val products = TipCatalog.productIds.map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(products)
            .build()

        billingClient.queryProductDetailsAsync(params) { billingResult, queryResult ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                val friendly = TipCatalog.formatFriendlyBillingError(
                    billingResult.responseCode,
                    billingResult.debugMessage
                )
                Log.w(TAG, "queryProductDetails failed (${billingResult.responseCode}): ${billingResult.debugMessage}")
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        statusMessage = friendly
                    )
                }
                return@queryProductDetailsAsync
            }

            val fetched = queryResult.productDetailsList
            val unfetched = queryResult.unfetchedProductList
            if (unfetched.isNotEmpty()) {
                Log.i(TAG, "Unfetched tip products: ${unfetched.joinToString { "${it.productId}:${it.statusCode}" }}")
            }

            val priceMap = mutableMapOf<String, String>()
            val titleMap = mutableMapOf<String, String>()
            synchronized(productDetailsById) {
                productDetailsById.clear()
                for (details in fetched) {
                    val offer = primaryOfferFor(details)
                    val formatted = offer?.formattedPrice
                    if (!formatted.isNullOrBlank()) {
                        productDetailsById[details.productId] = details
                        priceMap[details.productId] = formatted
                        if (details.name.isNotBlank()) {
                            titleMap[details.productId] = details.name
                        }
                    }
                }
            }

            val rows = TipCatalog.buildTierRows(priceMap, titleMap)
            val statusMsg = if (priceMap.isEmpty()) {
                "Tip options aren't live on Google Play yet. Once published in Play Console " +
                    "(IDs: ${TipCatalog.productIds.joinToString(", ")}), prices will appear here automatically."
            } else {
                null
            }

            _uiState.update {
                it.copy(
                    isLoading = false,
                    isPlayAvailable = true,
                    tiers = rows,
                    statusMessage = statusMsg,
                    tipsSentCount = prefs.tipsSentCount
                )
            }
        }
    }

    private fun queryAndConsumePendingTips() {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                purchases.forEach { purchase ->
                    processPurchase(purchase, emitPendingToast = false)
                }
            }
        }
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, purchases: MutableList<Purchase>?) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                purchases.orEmpty().forEach { purchase ->
                    processPurchase(purchase, emitPendingToast = true)
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _events.tryEmit(TipBillingEvent.Canceled)
            }
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                // Previous tip was not yet consumed; consume it now so user can tip again.
                queryAndConsumePendingTips()
                _events.tryEmit(
                    TipBillingEvent.Error(
                        TipCatalog.formatFriendlyBillingError(billingResult.responseCode)
                    )
                )
            }
            else -> {
                val friendly = TipCatalog.formatFriendlyBillingError(
                    billingResult.responseCode,
                    billingResult.debugMessage
                )
                Log.w(TAG, "onPurchasesUpdated error (${billingResult.responseCode}): ${billingResult.debugMessage}")
                _events.tryEmit(TipBillingEvent.Error(friendly))
            }
        }
    }

    private fun processPurchase(purchase: Purchase, emitPendingToast: Boolean) {
        val tipProductId = purchase.products.firstOrNull { TipCatalog.isKnownTipProduct(it) } ?: return
        when (purchase.purchaseState) {
            Purchase.PurchaseState.PENDING -> {
                if (emitPendingToast) {
                    _events.tryEmit(TipBillingEvent.Pending)
                }
            }
            Purchase.PurchaseState.PURCHASED -> {
                consumeTipPurchase(purchase, tipProductId)
            }
            else -> Unit
        }
    }

    private fun consumeTipPurchase(purchase: Purchase, productId: String) {
        val token = purchase.purchaseToken
        synchronized(consumingTokens) {
            if (token in completedTokens || !consumingTokens.add(token)) {
                return
            }
        }

        val consumeParams = ConsumeParams.newBuilder()
            .setPurchaseToken(token)
            .build()

        billingClient.consumeAsync(consumeParams) { consumeResult, _ ->
            if (consumeResult.responseCode == BillingClient.BillingResponseCode.OK) {
                synchronized(consumingTokens) {
                    consumingTokens.remove(token)
                    completedTokens.add(token)
                }
                val newCount = prefs.tipsSentCount + 1
                prefs.tipsSentCount = newCount
                _uiState.update { it.copy(tipsSentCount = newCount) }
                val tierTitle = TipCatalog.findByProductId(productId)?.defaultTitle ?: "Coffee"
                _events.tryEmit(TipBillingEvent.ThankYou(tierTitle = tierTitle, totalTipsSent = newCount))
            } else {
                synchronized(consumingTokens) {
                    consumingTokens.remove(token)
                }
                Log.w(TAG, "consumeAsync failed (${consumeResult.responseCode}): ${consumeResult.debugMessage}")
                _events.tryEmit(
                    TipBillingEvent.Error(
                        "Payment received, finalizing with Google Play. Reopen the app if needed."
                    )
                )
            }
        }
    }

    private fun primaryOfferFor(details: ProductDetails): ProductDetails.OneTimePurchaseOfferDetails? {
        return details.oneTimePurchaseOfferDetailsList?.firstOrNull()
            ?: details.oneTimePurchaseOfferDetails
    }

    companion object {
        private const val TAG = "TipBillingManager"
    }
}
