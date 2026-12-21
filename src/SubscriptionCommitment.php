<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * App Store commitment of a billing plan (iOS 26.4+): the total the user
 * agrees to pay over `period`, whatever the plan's billing cadence.
 */
final readonly class SubscriptionCommitment
{
    /**
     * @param string $formattedPrice Total of the commitment, localized by the store.
     * @param int $priceAmountMicros Total × 1,000,000.
     * @param string $period ISO 8601 duration of the commitment ("P1Y").
     */
    public function __construct(
        public string $formattedPrice,
        public int $priceAmountMicros,
        public string $priceCurrencyCode,
        public string $period,
    ) {
    }
}
