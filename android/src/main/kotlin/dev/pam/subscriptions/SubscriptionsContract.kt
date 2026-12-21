package dev.pam.subscriptions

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
