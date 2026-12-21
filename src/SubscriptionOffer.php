<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * A way to buy a subscription. On Google Play it is a base plan or an offer
 * (identified by `offerToken`); on the App Store it is the product itself or,
 * on iOS 26.4+, one of its billing plans (`billingPlan`). Pass it back to
 * Subscriptions::purchaseOffer() to buy exactly this offer.
 */
final readonly class SubscriptionOffer
{
    /**
     * @param list<SubscriptionPricingPhase> $phases In charge order; the last one is the regular price.
     * @param list<string> $tags Google Play offer tags set in the Play Console.
     * @param string $offerToken Google Play only; empty on iOS.
     * @param ?SubscriptionBillingPlan $billingPlan iOS 26.4+ only; null elsewhere.
     * @param ?SubscriptionInstallment $installment Google Play installment offers only.
     * @param ?SubscriptionCommitment $commitment iOS 26.4+ billing plans only.
     */
    public function __construct(
        public array $phases,
        public string $offerToken = '',
        public string $basePlanIdentifier = '',
        public string $offerIdentifier = '',
        public array $tags = [],
        public ?SubscriptionBillingPlan $billingPlan = null,
        public ?SubscriptionInstallment $installment = null,
        public ?SubscriptionCommitment $commitment = null,
    ) {
    }

    /** The regular price: the phase that applies after any trial or introductory price. */
    public function regularPhase(): ?SubscriptionPricingPhase
    {
        return $this->phases === [] ? null : $this->phases[array_key_last($this->phases)];
    }
}
