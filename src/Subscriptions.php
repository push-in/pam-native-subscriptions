<?php

declare(strict_types=1);

namespace Pam\Native\Subscriptions;

use Closure;
use InvalidArgumentException;
use Pam\Native\Modules\NativeModuleResult;
use Pam\Native\Modules\NativeModules;
use RuntimeException;

/**
 * StoreKit 2 and Google Play Billing subscriptions.
 *
 * Never grant durable entitlement from a device callback alone: send
 * `SubscriptionTransaction::$verification` to your server, verify it with
 * Apple or Google, then acknowledge.
 */
final class Subscriptions
{
    private const MODULE = 'subscriptions';

    private static int $nextListener = 1;

    /** @var array<int, array{listener: Closure, native: ?int}> */
    private static array $listeners = [];

    /**
     * Without $onError, a store error (no connection, billing unavailable)
     * completes with no products, as in 0.2.1. With $onError, it receives
     * the store's message instead and $complete is not called, so an empty
     * list always means the store knows none of the IDs.
     *
     * @param list<string> $ids
     * @param Closure(list<SubscriptionProduct>): void $complete
     * @param (Closure(string): void)|null $onError
     */
    public function products(array $ids, Closure $complete, ?Closure $onError = null): int
    {
        $this->ids($ids);

        return NativeModules::call(
            self::MODULE,
            'products',
            ['ids' => json_encode(array_values($ids), JSON_THROW_ON_ERROR)],
            static function (NativeModuleResult $result) use ($complete, $onError): void {
                if (self::failed($result, $onError)) {
                    return;
                }
                $complete(array_map(self::product(...), self::rows($result)));
            },
        );
    }

    /**
     * Buys a subscription. `$offerToken` picks a Google Play base plan or
     * offer; it can stay empty only when the product has a single one (with
     * more, the purchase fails as Failed and says so, instead of buying
     * whichever offer Play lists first). `$billingPlan` picks an App Store billing
     * plan on iOS 26.4+; asking for SubscriptionBillingPlan::Monthly on an
     * older iOS, or in an app built without the iOS 26.5 SDK, fails with a
     * message instead of buying the up-front plan. Each platform ignores the
     * other platform's argument.
     *
     * `$accountToken` ties the purchase to the signed-in account of your app:
     * a UUID your server keeps for that user (never an email or a raw user
     * ID). It is sent as the App Store `appAccountToken` and the Google Play
     * obfuscated account ID, comes back signed in the store's answer to your
     * server, and is on SubscriptionTransaction::$accountToken. Your server
     * then refuses a receipt bought by another account.
     *
     * @param Closure(SubscriptionTransaction): void $complete
     */
    public function purchase(
        string $productId,
        Closure $complete,
        string $offerToken = '',
        ?SubscriptionBillingPlan $billingPlan = null,
        string $accountToken = '',
    ): int {
        $this->ids([$productId]);
        if (strlen($offerToken) > 4096) {
            throw new InvalidArgumentException('Invalid offer token.');
        }
        $accountToken = self::accountToken($accountToken);

        return NativeModules::call(
            self::MODULE,
            'purchase',
            [
                'productId' => $productId,
                'offerToken' => $offerToken,
                'billingPlan' => $billingPlan === null ? 0 : $billingPlan->value,
                'accountToken' => $accountToken,
            ],
            static function (NativeModuleResult $result) use ($productId, $complete): void {
                // A failure carries a message, not a wire map.
                $complete($result->succeeded()
                    ? self::transactionFrom($result->values())
                    : new SubscriptionTransaction($productId, '', '', SubscriptionPurchaseState::Failed, $result->message()));
            },
        );
    }

    /**
     * Buys exactly the offer the user picked from SubscriptionProduct::$offers.
     * `$accountToken` is the same as in purchase().
     *
     * @param Closure(SubscriptionTransaction): void $complete
     */
    public function purchaseOffer(
        SubscriptionProduct $product,
        SubscriptionOffer $offer,
        Closure $complete,
        string $accountToken = '',
    ): int {
        return $this->purchase($product->identifier, $complete, $offer->offerToken, $offer->billingPlan, $accountToken);
    }

    /**
     * $onError works as in products(): with it, a store error (the user
     * dismissed the App Store sign-in, Play is not reachable) is reported
     * instead of looking like an account without subscriptions.
     *
     * @param Closure(list<SubscriptionTransaction>): void $complete
     * @param (Closure(string): void)|null $onError
     */
    public function restore(Closure $complete, ?Closure $onError = null): int
    {
        return NativeModules::call(
            self::MODULE,
            'restore',
            [],
            static function (NativeModuleResult $result) use ($complete, $onError): void {
                if (self::failed($result, $onError)) {
                    return;
                }
                $complete(array_map(self::transactionFrom(...), self::rows($result)));
            },
        );
    }

    /** @param Closure(bool): void $complete */
    public function acknowledge(SubscriptionTransaction $transaction, Closure $complete): int
    {
        if ($transaction->verification === '' || $transaction->transactionIdentifier === '') {
            throw new InvalidArgumentException('A verified transaction is required.');
        }

        return NativeModules::call(
            self::MODULE,
            'acknowledge',
            ['verification' => $transaction->verification, 'transactionId' => $transaction->transactionIdentifier],
            static fn (NativeModuleResult $result) => $complete($result->succeeded()),
        );
    }

    /**
     * Transactions the store reports outside a purchase() call: App Store
     * renewals (each monthly payment of a billing plan is one), refunds and
     * revocations, purchases finished on another device, and Google Play
     * purchases that leave the pending state. iOS listens from app start, so
     * the last few updates that arrive before this call are delivered to the
     * first listener. Verify and acknowledge them like a purchase.
     *
     * An exception thrown by the listener does not stop the updates: the next
     * one is still delivered. If the platform cannot start the updates (an
     * older host without the method, for example), $onError receives the
     * reason; without $onError it is reported as a module error.
     *
     * @param Closure(SubscriptionTransaction): void $listener
     * @param (Closure(string): void)|null $onError
     * @return int Pass to stopTransactionUpdates().
     */
    public function onTransactionUpdate(Closure $listener, ?Closure $onError = null): int
    {
        $id = self::$nextListener++;
        self::$listeners[$id] = ['listener' => $listener, 'native' => null];
        NativeModules::call(
            self::MODULE,
            'watch',
            [],
            static function (NativeModuleResult $result) use ($id, $onError): void {
                $native = (int) ($result->succeeded() ? ($result->values()['subscription'] ?? 0) : 0);
                if (!isset(self::$listeners[$id])) {
                    // Stopped before the platform answered.
                    if ($native > 0) {
                        NativeModules::call(self::MODULE, 'stop', ['subscription' => $native], static fn (): null => null);
                    }

                    return;
                }
                if ($native <= 0) {
                    unset(self::$listeners[$id]);
                    $reason = 'Subscription updates failed to start: '.$result->message();
                    if ($onError !== null) {
                        $onError($reason);

                        return;
                    }

                    throw new RuntimeException($reason);
                }
                self::$listeners[$id]['native'] = $native;
                self::next($id);
            },
        );

        return $id;
    }

    public function stopTransactionUpdates(int $listener): void
    {
        $entry = self::$listeners[$listener] ?? null;
        unset(self::$listeners[$listener]);
        if ($entry !== null && $entry['native'] !== null) {
            NativeModules::call(self::MODULE, 'stop', ['subscription' => $entry['native']], static fn (): null => null);
        }
    }

    private static function next(int $id): void
    {
        $native = self::$listeners[$id]['native'] ?? null;
        if ($native === null) {
            return;
        }
        NativeModules::call(
            self::MODULE,
            'next',
            ['subscription' => $native],
            static function (NativeModuleResult $result) use ($id): void {
                $entry = self::$listeners[$id] ?? null;
                if ($entry === null) {
                    return;
                }
                if (!$result->succeeded()) {
                    // The host closed the channel (stop, reload or teardown).
                    unset(self::$listeners[$id]);

                    return;
                }
                try {
                    ($entry['listener'])(self::transactionFrom($result->values()));
                } finally {
                    // A listener that throws (its server call failed, say)
                    // must not lose the renewals and refunds that follow.
                    self::next($id);
                }
            },
        );
    }

    /**
     * A failure carries the store's message, not a wire map: hand it to
     * $onError when the app asked for it.
     *
     * @param (Closure(string): void)|null $onError
     */
    private static function failed(NativeModuleResult $result, ?Closure $onError): bool
    {
        if ($result->succeeded() || $onError === null) {
            return false;
        }
        $onError($result->message());

        return true;
    }

    /** @return list<array<array-key, mixed>> */
    private static function rows(NativeModuleResult $result): array
    {
        if (!$result->succeeded()) {
            return [];
        }
        $rows = json_decode((string) ($result->values()['json'] ?? '[]'), true);

        return is_array($rows) ? array_values(array_filter($rows, is_array(...))) : [];
    }

    /** @param array<array-key, mixed> $row */
    private static function product(array $row): SubscriptionProduct
    {
        $offers = [];
        foreach (self::listOf($row['offers'] ?? null) as $offer) {
            $offers[] = self::offer($offer);
        }

        return new SubscriptionProduct(
            self::string($row, 'id'),
            self::string($row, 'title'),
            self::string($row, 'description'),
            self::string($row, 'price'),
            self::string($row, 'offerToken'),
            $offers,
        );
    }

    /** @param array<array-key, mixed> $row */
    private static function offer(array $row): SubscriptionOffer
    {
        $phases = [];
        foreach (self::listOf($row['phases'] ?? null) as $phase) {
            $phases[] = new SubscriptionPricingPhase(
                self::string($phase, 'formattedPrice'),
                self::int($phase, 'priceAmountMicros'),
                self::string($phase, 'priceCurrencyCode'),
                self::string($phase, 'billingPeriod'),
                max(0, self::int($phase, 'billingCycleCount')),
                SubscriptionRecurrenceMode::tryFrom(self::int($phase, 'recurrenceMode'))
                    ?? SubscriptionRecurrenceMode::InfiniteRecurring,
            );
        }
        $tags = array_values(array_filter(
            is_array($row['tags'] ?? null) ? $row['tags'] : [],
            is_string(...),
        ));
        $installment = is_array($row['installment'] ?? null) ? $row['installment'] : null;
        $commitment = is_array($row['commitment'] ?? null) ? $row['commitment'] : null;

        return new SubscriptionOffer(
            $phases,
            self::string($row, 'offerToken'),
            self::string($row, 'basePlanId'),
            self::string($row, 'offerId'),
            $tags,
            SubscriptionBillingPlan::tryFrom(self::int($row, 'billingPlan')),
            $installment === null ? null : new SubscriptionInstallment(
                self::int($installment, 'commitmentPaymentsCount'),
                self::int($installment, 'subsequentCommitmentPaymentsCount'),
            ),
            $commitment === null ? null : new SubscriptionCommitment(
                self::string($commitment, 'formattedPrice'),
                self::int($commitment, 'priceAmountMicros'),
                self::string($commitment, 'priceCurrencyCode'),
                self::string($commitment, 'period'),
            ),
        );
    }

    /** @param array<array-key, mixed> $row */
    private static function transactionFrom(array $row): SubscriptionTransaction
    {
        return new SubscriptionTransaction(
            self::string($row, 'productId'),
            self::string($row, 'transactionId'),
            self::string($row, 'verification'),
            SubscriptionPurchaseState::tryFrom(self::int($row, 'state')) ?? SubscriptionPurchaseState::Failed,
            accountToken: strtolower(self::string($row, 'accountToken')),
        );
    }

    /**
     * The App Store only takes a UUID as appAccountToken, so both platforms
     * get one (36 characters, under Play's 64-character limit), lowercase as
     * Apple's server API reports it.
     */
    private static function accountToken(string $token): string
    {
        if ($token === '') {
            return '';
        }
        if (preg_match('/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/Di', $token) !== 1) {
            throw new InvalidArgumentException('The account token must be a UUID (8-4-4-4-12 hexadecimal digits).');
        }

        return strtolower($token);
    }

    /** @return list<array<array-key, mixed>> */
    private static function listOf(mixed $value): array
    {
        return is_array($value) ? array_values(array_filter($value, is_array(...))) : [];
    }

    /** @param array<array-key, mixed> $row */
    private static function string(array $row, string $key): string
    {
        $value = $row[$key] ?? '';

        return is_scalar($value) ? (string) $value : '';
    }

    /** @param array<array-key, mixed> $row */
    private static function int(array $row, string $key): int
    {
        $value = $row[$key] ?? 0;

        return is_int($value) || is_float($value) || (is_string($value) && is_numeric($value)) ? (int) $value : 0;
    }

    /** @param array<mixed> $ids */
    private function ids(array $ids): void
    {
        if ($ids === [] || count($ids) > 100) {
            throw new InvalidArgumentException('Provide between 1 and 100 product IDs.');
        }
        foreach ($ids as $id) {
            if (!is_string($id) || preg_match('/^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$/D', $id) !== 1) {
                throw new InvalidArgumentException('Invalid product ID.');
            }
        }
    }
}
