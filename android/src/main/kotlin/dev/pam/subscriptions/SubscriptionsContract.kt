package dev.pam.subscriptions

import org.json.JSONArray
import org.json.JSONObject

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
 * The `products` wire rows, kept free of Play Billing types so the JVM tests
 * check them against the same recorded payloads as the PHP contract.
 */
internal object SubscriptionsContract {
    /**
     * One row per base plan or offer, as since 0.1.0: `price` is the regular
     * (last) phase and `offers` holds that row's offer. A product without
     * offers still gets one row.
     */
    fun productRows(products: List<ProductRow>): JSONArray {
        val rows = JSONArray()
        for (product in products) {
            if (product.offers.isEmpty()) {
                rows.put(row(product, null))
            } else {
                product.offers.forEach { rows.put(row(product, it)) }
            }
        }
        return rows
    }

    private fun row(product: ProductRow, offer: OfferRow?): JSONObject =
        JSONObject()
            .put("id", product.id)
            .put("title", product.title)
            .put("description", product.description)
            .put("price", offer?.phases?.lastOrNull()?.formattedPrice.orEmpty())
            .put("offerToken", offer?.offerToken.orEmpty())
            .put("offers", JSONArray().apply { offer?.let { put(offer(it)) } })

    private fun offer(offer: OfferRow): JSONObject {
        val value = JSONObject()
            .put("offerToken", offer.offerToken)
            .put("basePlanId", offer.basePlanId)
            .put("offerId", offer.offerId)
            .put("tags", JSONArray(offer.tags))
            .put("phases", JSONArray().apply { offer.phases.forEach { put(phase(it)) } })
        offer.installment?.let {
            value.put(
                "installment",
                JSONObject()
                    .put("commitmentPaymentsCount", it.commitmentPaymentsCount)
                    .put("subsequentCommitmentPaymentsCount", it.subsequentCommitmentPaymentsCount),
            )
        }
        return value
    }

    private fun phase(phase: PhaseRow): JSONObject =
        JSONObject()
            .put("formattedPrice", phase.formattedPrice)
            .put("priceAmountMicros", phase.priceAmountMicros)
            .put("priceCurrencyCode", phase.priceCurrencyCode)
            .put("billingPeriod", phase.billingPeriod)
            .put("billingCycleCount", phase.billingCycleCount)
            .put("recurrenceMode", phase.recurrenceMode)
}
