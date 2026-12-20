<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

/**
 * A subscription from the store catalog.
 *
 * Google Play returns one product per base plan or offer, as since 0.1.0, so
 * `offers` holds that row's offer. The App Store returns one product, and
 * `offers` lists its billing plans (iOS 26.4+) or the product's own price.
 * `price` and `offerToken` keep their 0.2 meaning: the regular price, and the
 * token to pass to Subscriptions::purchase().
 */
final readonly class SubscriptionProduct
{
    /**
     * @param list<SubscriptionOffer> $offers
     */
    public function __construct(
        public string $identifier,
        public string $title,
        public string $description,
        public string $price,
        public string $offerToken = '',
        public array $offers = [],
    ) {
    }
}
