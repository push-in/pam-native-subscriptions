<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * One step of an offer's price: a free trial, an introductory price or the
 * regular price. Phases are listed in the order the store charges them.
 */
final readonly class SubscriptionPricingPhase
{
    /**
     * @param string $formattedPrice Localized by the store, ready to display ("R$ 19,90").
     * @param int $priceAmountMicros Price × 1,000,000 (19.90 → 19_900_000); 0 for a free phase.
     * @param string $priceCurrencyCode ISO 4217 code ("BRL").
     * @param string $billingPeriod ISO 8601 duration of one cycle ("P1M", "P1Y", "P7D").
     * @param int $billingCycleCount Cycles in this phase; 0 when it renews indefinitely.
     */
    public function __construct(
        public string $formattedPrice,
        public int $priceAmountMicros,
        public string $priceCurrencyCode,
        public string $billingPeriod,
        public int $billingCycleCount,
        public SubscriptionRecurrenceMode $recurrenceMode,
    ) {
    }
}
