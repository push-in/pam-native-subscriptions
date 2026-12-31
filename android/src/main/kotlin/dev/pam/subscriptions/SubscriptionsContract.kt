package dev.pam.subscriptions

import java.util.concurrent.atomic.AtomicReference

/** One Play Billing pricing phase, as `ProductDetails.PricingPhase` reports it. */
internal data class PhaseRow(
    val formattedPrice: String,
    val priceAmountMicros: Long,
    val priceCurrencyCode: String,
    val billingPeriod: String,
    val billingCycleCount: Int,
    val recurrenceMode: Int,
)

/** `ProductDetails.InstallmentPlanDetails` (installment subscriptions, PBL 7+). */
internal data class InstallmentRow(
    val commitmentPaymentsCount: Int,
    val subsequentCommitmentPaymentsCount: Int,
)

internal data class OfferRow(
    val offerToken: String,
    val basePlanId: String,
    val offerId: String,
    val tags: List<String>,
    val phases: List<PhaseRow>,
    val installment: InstallmentRow?,
)

internal data class ProductRow(
    val id: String,
    val title: String,
    val description: String,
    val offers: List<OfferRow>,
)

/**
 * The `products` wire rows as plain lists and maps (the module serializes them
 * with org.json), kept free of Play Billing and org.json types so the JVM tests
 * check them against the same recorded payloads as the PHP contract.
 */
internal object SubscriptionsContract {
    private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

    /**
     * The purchase's obfuscated account ID: none for an empty token, and an
     * error for anything that is not a UUID (PHP refuses it first; the App
     * Store takes only a UUID, so both platforms get the same value, well
     * under Play's 64-character limit).
     */
    fun obfuscatedAccountId(token: String): String? = when {
        token.isEmpty() -> null
        UUID_PATTERN.matches(token) -> token.lowercase()
        else -> throw IllegalArgumentException("The account token must be a UUID.")
    }

    /**
     * One row per base plan or offer, as since 0.1.0: `price` is the regular
     * (last) phase and `offers` holds that row's offer. A product without
     * offers still gets one row.
     */
    fun productRows(products: List<ProductRow>): List<Map<String, Any>> =
        products.flatMap { product ->
            if (product.offers.isEmpty()) listOf(row(product, null)) else product.offers.map { row(product, it) }
        }

    private fun row(product: ProductRow, offer: OfferRow?): Map<String, Any> =
        linkedMapOf(
            "id" to product.id,
            "title" to product.title,
            "description" to product.description,
            "price" to offer?.phases?.lastOrNull()?.formattedPrice.orEmpty(),
            "offerToken" to offer?.offerToken.orEmpty(),
            "offers" to listOfNotNull(offer?.let(::offer)),
        )

    private fun offer(offer: OfferRow): Map<String, Any> {
        val value = linkedMapOf<String, Any>(
            "offerToken" to offer.offerToken,
            "basePlanId" to offer.basePlanId,
            "offerId" to offer.offerId,
            "tags" to offer.tags,
            "phases" to offer.phases.map(::phase),
        )
        offer.installment?.let {
            value["installment"] = linkedMapOf(
                "commitmentPaymentsCount" to it.commitmentPaymentsCount,
                "subsequentCommitmentPaymentsCount" to it.subsequentCommitmentPaymentsCount,
            )
        }
        return value
    }

    private fun phase(phase: PhaseRow): Map<String, Any> =
        linkedMapOf(
            "formattedPrice" to phase.formattedPrice,
            "priceAmountMicros" to phase.priceAmountMicros,
            "priceCurrencyCode" to phase.priceCurrencyCode,
            "billingPeriod" to phase.billingPeriod,
            "billingCycleCount" to phase.billingCycleCount,
            "recurrenceMode" to phase.recurrenceMode,
        )
}

/** A Play offer as purchase() sees it (`ProductDetails.SubscriptionOfferDetails`). */
internal data class OfferChoice(val offerToken: String, val basePlanId: String, val offerId: String)

/**
 * The offer token purchase() buys: the requested one, or the only offer the
 * product has. With more than one and no token there is no right guess (Play
 * does not promise an order, and a trial, a discount and another base plan
 * charge differently), so the purchase fails with the offers to pick from.
 */
internal fun chooseOffer(offers: List<OfferChoice>, requested: String): String {
    if (requested.isNotEmpty()) {
        return offers.firstOrNull { it.offerToken == requested }?.offerToken
            ?: throw IllegalArgumentException("Subscription offer not found.")
    }
    return when (offers.size) {
        0 -> throw IllegalArgumentException("Subscription offer not found.")
        1 -> offers.single().offerToken
        else -> throw IllegalArgumentException(
            "This subscription has ${offers.size} offers (" +
                offers.joinToString { if (it.offerId.isEmpty()) it.basePlanId else "${it.basePlanId}/${it.offerId}" } +
                "): pass the offerToken of the one to buy, from products().",
        )
    }
}

/**
 * The purchase() that owns the Play Billing sheet. Play shows one billing
 * flow at a time and answers every flow, and every purchase that changes
 * outside one, through the same onPurchasesUpdated, so a second purchase()
 * must not take over the first one's callback.
 */
internal class PurchaseFlow<C : Any> {
    class Entry<C>(val productId: String, val completion: C) {
        /** Set when the sheet is shown: only then can Play answer this purchase. */
        @Volatile
        var launched = false
    }

    private val current = AtomicReference<Entry<C>?>(null)

    /** The new purchase, or null when another one is still running. */
    fun begin(productId: String, completion: C): Entry<C>? =
        Entry(productId, completion).takeIf { current.compareAndSet(null, it) }

    /** The purchase whose sheet is showing, the only one Play can answer. */
    fun launched(): Entry<C>? = current.get()?.takeIf { it.launched }

    /** True only for the caller that ends [entry]: each completion runs once. */
    fun end(entry: Entry<C>): Boolean = current.compareAndSet(entry, null)

    /**
     * Runs one step of [entry]'s purchase. An exception ends the purchase
     * through [fail], so a step that throws (building the Play params,
     * launching the sheet) never leaves every later purchase() "in progress".
     * An exception after the purchase already ended is not this purchase's
     * answer and is rethrown.
     */
    inline fun guard(entry: Entry<C>, fail: (C, String) -> Unit, step: () -> Unit) {
        try {
            step()
        } catch (e: Exception) {
            if (!end(entry)) throw e
            fail(entry.completion, e.message ?: e.javaClass.name)
        }
    }

    fun clear() = current.set(null)
}

/** Where the purchases of one successful onPurchasesUpdated go. */
internal data class Routing<P>(val answer: P?, val updates: List<P>)

/**
 * The first purchase of [productId] answers the running purchase(); every
 * other one (a pending purchase that completed, one bought outside the app)
 * is a transaction update. Without a running purchase all are updates.
 */
internal fun <P> route(productId: String?, purchases: List<P>, productsOf: (P) -> List<String>): Routing<P> {
    val answer = productId?.let { id -> purchases.firstOrNull { id in productsOf(it) } }
    return Routing(answer, purchases.filter { it !== answer })
}
