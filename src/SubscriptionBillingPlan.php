<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * How an App Store subscription with a commitment is paid (iOS 26.4+).
 * `UpFront` charges the whole commitment at once (the default plan);
 * `Monthly` charges every month during a 12-month commitment.
 * Google Play has no billing plans: an installment offer is its own offer.
 */
enum SubscriptionBillingPlan: int
{
    case UpFront = 1;
    case Monthly = 2;
}
