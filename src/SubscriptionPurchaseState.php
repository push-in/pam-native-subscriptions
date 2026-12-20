<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

enum SubscriptionPurchaseState: int
{
    case Purchased = 1;
    case Pending = 2;
    case Cancelled = 3;
    case Failed = 4;
    /** Refunded or revoked by the store (App Store transaction updates). */
    case Revoked = 5;
}
