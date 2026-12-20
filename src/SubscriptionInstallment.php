<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * Google Play installment subscription (Brazil, France, Italy and Spain):
 * the user commits to a number of monthly payments. The phase price is the
 * price of one installment.
 */
final readonly class SubscriptionInstallment
{
    /**
     * @param int $commitmentPaymentsCount Payments in the first commitment (12 for a yearly plan paid monthly).
     * @param int $subsequentCommitmentPaymentsCount Payments in each renewed commitment; 0 when the plan renews into a regular subscription.
     */
    public function __construct(
        public int $commitmentPaymentsCount,
        public int $subsequentCommitmentPaymentsCount,
    ) {
    }
}
