package dev.pam.subscriptions

import android.content.Context
import androidx.activity.ComponentActivity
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
import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import dev.pam.nativeapp.modules.NativeModule
import dev.pam.nativeapp.modules.WatchChannel
import dev.pam.nativeapp.protocol.WireMap
import dev.pam.nativeapp.protocol.WireValue
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

class SubscriptionsModule(context: Context) : NativeModule, PurchasesUpdatedListener, AutoCloseable {
    private val activity = context as? ComponentActivity
    private val flow = PurchaseFlow<ModuleCompletion>()
    private val updates = TransactionUpdates()
    private val unacknowledgedQueried = AtomicBoolean(false)
    private val client = BillingClient.newBuilder(context.applicationContext)
        .setListener(this)
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    override fun invoke(method: String, payload: ByteArray, completion: ModuleCompletion) {
        val values = runCatching { WireMap.decode(payload) }.getOrElse {
            completion.fail(it.message.orEmpty())
            return
        }
        when (method) {
            // Updates only need the listener registered; a store that is not
            // reachable yet still delivers them once the client connects.
            "watch" -> {
                ready(null) { if (unacknowledgedQueried.compareAndSet(false, true)) offerUnacknowledged() }
                completion.ok(mapOf("subscription" to WireValue.Integer(updates.watch().toLong())))
            }
            "next" -> updates.next(values.integer("subscription").toInt(), completion)
            "stop" -> {
                updates.stop(values.integer("subscription").toInt())
                completion.ok()
            }
            "products" -> ready(completion) { products(values, completion) }
            "purchase" -> ready(completion) { purchase(values, completion) }
            "restore" -> ready(completion) { restore(completion) }
            "acknowledge" -> ready(completion) { acknowledge(values, completion) }
            else -> completion.fail("Unknown method: $method")
        }
    }

    private fun ready(completion: ModuleCompletion?, action: () -> Unit) {
        if (client.isReady) {
            action()
            return
        }
        client.startConnection(
            object : BillingClientStateListener {
                override fun onBillingServiceDisconnected() {}

                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        action()
                    } else {
                        completion?.fail(result.debugMessage)
                    }
                }
            },
        )
    }

    private fun products(values: Map<String, WireValue>, completion: ModuleCompletion) {
        val ids = JSONArray(values.text("ids"))
        val products = (0 until ids.length()).map { subscriptionProduct(ids.getString(it)) }
        client.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(products).build()) { result, details ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                completion.fail(result.debugMessage)
                return@queryProductDetailsAsync
            }
            val rows = JSONArray(SubscriptionsContract.productRows(details.productDetailsList.map(::productRow)))
            completion.ok(mapOf("json" to WireValue.Text(rows.toString())))
        }
    }

    private fun purchase(values: Map<String, WireValue>, completion: ModuleCompletion) {
        val activity = activity ?: run {
            completion.fail("Subscriptions require an Activity context.")
            return
        }
        val id = values.text("productId")
        val requested = values.text("offerToken")
        val account = runCatching { SubscriptionsContract.obfuscatedAccountId(values.text("accountToken")) }.getOrElse {
            completion.fail(it.message.orEmpty())
            return
        }
        val entry = flow.begin(id, completion) ?: run {
            completion.fail("Another purchase is in progress.")
            return
        }
        val fail = { completion: ModuleCompletion, message: String -> completion.fail(message) }
        flow.guard(entry, fail) {
            val query = QueryProductDetailsParams.newBuilder().setProductList(listOf(subscriptionProduct(id))).build()
            client.queryProductDetailsAsync(query) { result, details ->
                flow.guard(entry, fail) {
                    val product = details.productDetailsList.firstOrNull()
                    if (result.responseCode != BillingClient.BillingResponseCode.OK || product == null) {
                        if (flow.end(entry)) completion.fail(result.debugMessage.ifEmpty { "Product not found." })
                        return@queryProductDetailsAsync
                    }
                    val offers = product.subscriptionOfferDetails.orEmpty().map { OfferChoice(it.offerToken, it.basePlanId, it.offerId.orEmpty()) }
                    val token = runCatching { chooseOffer(offers, requested) }.getOrElse {
                        if (flow.end(entry)) completion.fail(it.message.orEmpty())
                        return@queryProductDetailsAsync
                    }
                    val params = BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(product)
                        .setOfferToken(token)
                        .build()
                    val billing = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(params))
                    account?.let(billing::setObfuscatedAccountId)
                    entry.launched = true
                    val launch = client.launchBillingFlow(activity, billing.build())
                    if (launch.responseCode != BillingClient.BillingResponseCode.OK && flow.end(entry)) {
                        completion.fail(launch.debugMessage)
                    }
                }
            }
        }
    }

    override fun onPurchasesUpdated(result: BillingResult, purchases: MutableList<Purchase>?) {
        val entry = flow.launched()
        if (result.responseCode == BillingClient.BillingResponseCode.OK) {
            // Purchases of another product are not this flow's answer: a
            // pending purchase that completed, or one finished outside the app.
            val routing = route(entry?.productId, purchases.orEmpty()) { it.products }
            routing.updates.forEach { updates.offer(WireMap.encode(transaction(it))) }
            when {
                entry == null -> Unit
                routing.answer != null -> if (flow.end(entry)) entry.completion.ok(transaction(routing.answer))
                purchases.isNullOrEmpty() -> if (flow.end(entry)) entry.completion.fail(result.debugMessage)
            }
            return
        }
        if (entry == null || !flow.end(entry)) {
            return
        }
        if (result.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            entry.completion.ok(transaction("", "", "", STATE_CANCELLED))
        } else {
            entry.completion.fail(result.debugMessage)
        }
    }

    /**
     * Purchases that completed while the app was not running (a pending
     * payment, a purchase from the Play Store) reach no listener, and Play
     * refunds a purchase that is not acknowledged within three days. The
     * first listener gets them as updates, as iOS replays unfinished
     * transactions on `Transaction.updates`.
     */
    private fun offerUnacknowledged() {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                unacknowledgedQueried.set(false)
                return@queryPurchasesAsync
            }
            purchases
                .filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged }
                .forEach { updates.offer(WireMap.encode(transaction(it))) }
        }
    }

    private fun restore(completion: ModuleCompletion) {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                completion.fail(result.debugMessage)
                return@queryPurchasesAsync
            }
            val rows = JSONArray()
            purchases.forEach { purchase ->
                val row = JSONObject()
                transaction(purchase).forEach { (key, value) ->
                    row.put(key, (value as? WireValue.Text)?.value ?: (value as WireValue.Integer).value)
                }
                rows.put(row)
            }
            completion.ok(mapOf("json" to WireValue.Text(rows.toString())))
        }
    }

    private fun acknowledge(values: Map<String, WireValue>, completion: ModuleCompletion) {
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(values.text("verification")).build()
        client.acknowledgePurchase(params) {
            if (it.responseCode == BillingClient.BillingResponseCode.OK) completion.ok() else completion.fail(it.debugMessage)
        }
    }

    override fun close() {
        flow.clear()
        updates.close()
        client.endConnection()
    }

    private fun productRow(product: ProductDetails): ProductRow =
        ProductRow(
            id = product.productId,
            title = product.title,
            description = product.description,
            offers = product.subscriptionOfferDetails.orEmpty().map { offer ->
                OfferRow(
                    offerToken = offer.offerToken,
                    basePlanId = offer.basePlanId,
                    offerId = offer.offerId.orEmpty(),
                    tags = offer.offerTags,
                    phases = offer.pricingPhases.pricingPhaseList.map {
                        PhaseRow(it.formattedPrice, it.priceAmountMicros, it.priceCurrencyCode, it.billingPeriod, it.billingCycleCount, it.recurrenceMode)
                    },
                    installment = offer.installmentPlanDetails?.let {
                        InstallmentRow(it.installmentPlanCommitmentPaymentsCount, it.subsequentInstallmentPlanCommitmentPaymentsCount)
                    },
                )
            },
        )

    private fun subscriptionProduct(id: String) =
        QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(BillingClient.ProductType.SUBS).build()

    private fun transaction(purchase: Purchase) =
        transaction(
            purchase.products.firstOrNull().orEmpty(),
            purchase.orderId.orEmpty(),
            purchase.purchaseToken,
            if (purchase.purchaseState == Purchase.PurchaseState.PENDING) STATE_PENDING else STATE_PURCHASED,
            purchase.accountIdentifiers?.obfuscatedAccountId.orEmpty(),
        )

    private fun transaction(product: String, id: String, token: String, state: Long, account: String = "") =
        mapOf(
            "productId" to WireValue.Text(product),
            "transactionId" to WireValue.Text(id),
            "verification" to WireValue.Text(token),
            "state" to WireValue.Integer(state),
            "accountToken" to WireValue.Text(account),
        )

    private fun Map<String, WireValue>.text(key: String) = (get(key) as? WireValue.Text)?.value.orEmpty()

    private fun Map<String, WireValue>.integer(key: String) = (get(key) as? WireValue.Integer)?.value ?: 0L

    private fun ModuleCompletion.ok(values: Map<String, WireValue> = emptyMap()) =
        complete(ModuleResultStatus.SUCCESS, WireMap.encode(values))

    private fun ModuleCompletion.fail(message: String) =
        complete(ModuleResultStatus.FAILURE, message.take(1024).toByteArray())

    private companion object {
        const val STATE_PURCHASED = 1L
        const val STATE_PENDING = 2L
        const val STATE_CANCELLED = 3L
    }
}

/**
 * Fans store updates out to every PHP listener. Updates that arrive before
 * the first listener are kept (the last [BACKLOG]) for it, as a WatchChannel
 * keeps unread values.
 */
internal class TransactionUpdates {
    private val channels = LinkedHashMap<Int, WatchChannel>()
    private val backlog = ArrayDeque<ByteArray>()
    private var nextId = 1
    private var closed = false

    fun watch(): Int {
        val channel = WatchChannel()
        val (id, pending) = synchronized(this) {
            if (closed) channel.close()
            val id = nextId++
            if (!closed) channels[id] = channel
            id to backlog.toList().also { backlog.clear() }
        }
        pending.forEach(channel::offer)
        return id
    }

    fun next(id: Int, completion: ModuleCompletion) {
        val channel = synchronized(this) { channels[id] }
        if (channel == null) {
            completion.complete(ModuleResultStatus.FAILURE, "Observation is closed".toByteArray())
        } else {
            channel.next(completion)
        }
    }

    fun stop(id: Int) {
        synchronized(this) { channels.remove(id) }?.close()
    }

    fun offer(payload: ByteArray) {
        val targets = synchronized(this) {
            if (closed) return
            if (channels.isEmpty()) {
                if (backlog.size >= BACKLOG) backlog.removeFirst()
                backlog.addLast(payload)
            }
            channels.values.toList()
        }
        targets.forEach { it.offer(payload) }
    }

    fun close() {
        val targets = synchronized(this) {
            closed = true
            backlog.clear()
            channels.values.toList().also { channels.clear() }
        }
        targets.forEach(WatchChannel::close)
    }

    private companion object {
        const val BACKLOG = 4
    }
}
