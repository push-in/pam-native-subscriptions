<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/** How a pricing phase repeats; the same three modes as Google Play Billing. */
enum SubscriptionRecurrenceMode: int
{
    /** Renews until the subscription is cancelled. */
    case InfiniteRecurring = 1;
    /** Repeats `billingCycleCount` times (a free trial or an introductory price), then the next phase starts. */
    case FiniteRecurring = 2;
    /** Charged once: a prepaid plan or an introductory price paid up front. */
    case NonRecurring = 3;
}
