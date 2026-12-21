<?php

declare(strict_types=1);

use Pam\Native\Internal\Runtime;
use Pam\Native\Internal\Wire;
use Pam\Native\ModuleResultStatus;
use Pam\Native\Subscriptions\SubscriptionBillingPlan;
use Pam\Native\Subscriptions\SubscriptionOffer;
use Pam\Native\Subscriptions\SubscriptionProduct;
use Pam\Native\Subscriptions\SubscriptionPurchaseState;
use Pam\Native\Subscriptions\SubscriptionRecurrenceMode;
use Pam\Native\Subscriptions\Subscriptions;
use Pam\Native\Subscriptions\SubscriptionTransaction;

require __DIR__.'/harness.php';

$subscriptions = new Subscriptions();

/**
 * Calls products() and answers it with the rows a host sends.
 *
 * @return list<SubscriptionProduct>
 */
$catalog = static function (string $json) use ($subscriptions): array {
    $received = null;
    $request = $subscriptions->products(['pro'], static function (array $products) use (&$received): void {
        $received = $products;
    });
    Runtime::dispatchModuleResult($request, ModuleResultStatus::Success->value, Wire::map(['json' => $json]));

    return $received ?? throw new RuntimeException('products() did not complete.');
};
$sorted = static function (array $values): array {
    ksort($values);

    return $values;
};
$fixture = static fn (string $name): string => (string) file_get_contents(__DIR__.'/fixtures/'.$name.'.json');

// Integer-backed enums stay sequential (README rule).
$assert(array_map(static fn ($x) => $x->value, SubscriptionPurchaseState::cases()) === [1, 2, 3, 4, 5], 'SubscriptionPurchaseState must stay sequential.');
$assert(array_map(static fn ($x) => $x->value, SubscriptionBillingPlan::cases()) === [1, 2], 'SubscriptionBillingPlan must stay sequential.');
$assert(array_map(static fn ($x) => $x->value, SubscriptionRecurrenceMode::cases()) === [1, 2, 3], 'SubscriptionRecurrenceMode must keep the Play Billing values.');

try {
    $subscriptions->products(['../bad'], static fn () => null);
    $assert(false, 'Invalid product IDs must be rejected.');
} catch (InvalidArgumentException) {
    $assert(true, '');
}

// products(): the call and the 0.2 payload (no offers) keep working.
$legacy = $catalog('[{"id":"pro","title":"Pro","description":"All","price":"$4.99","offerToken":"tok"}]');
$call = $lastCall();
$assert($call['module'] === 'subscriptions' && $call['method'] === 'products' && Wire::decodeMap($call['payload']) === ['ids' => '["pro"]'], 'products() must send the ids as JSON.');
$assert(count($legacy) === 1 && $legacy[0]->identifier === 'pro' && $legacy[0]->price === '$4.99' && $legacy[0]->offerToken === 'tok' && $legacy[0]->offers === [], 'A 0.2 host payload must still decode, with no offers.');

// Android: a 12-installment base plan and a monthly plan with a free trial.
$android = $catalog($fixture('android-products'));
$assert(count($android) === 2 && $android[0]->price === 'R$ 19,90' && $android[0]->offerToken === 'token-annual-installments', 'Android rows keep price and offerToken.');
$installments = $android[0]->offers[0] ?? null;
$assert(
    $installments instanceof SubscriptionOffer
        && count($android[0]->offers) === 1
        && $installments->basePlanIdentifier === 'annual-installments'
        && $installments->offerToken === 'token-annual-installments'
        && $installments->billingPlan === null
        && $installments->commitment === null
        && $installments->installment?->commitmentPaymentsCount === 12
        && $installments->installment->subsequentCommitmentPaymentsCount === 12,
    'The Play installment offer must reach PHP with 12 commitment payments.',
);
$phase = $installments->regularPhase();
$assert(
    $phase !== null
        && $phase->formattedPrice === 'R$ 19,90'
        && $phase->priceAmountMicros === 19_900_000
        && $phase->priceCurrencyCode === 'BRL'
        && $phase->billingPeriod === 'P1M'
        && $phase->billingCycleCount === 0
        && $phase->recurrenceMode === SubscriptionRecurrenceMode::InfiniteRecurring,
    'The installment phase must carry the monthly installment price.',
);
$trial = $android[1]->offers[0];
$assert(
    $trial->offerIdentifier === 'trial-7d'
        && $trial->tags === ['trial']
        && $trial->installment === null
        && count($trial->phases) === 2
        && $trial->phases[0]->priceAmountMicros === 0
        && $trial->phases[0]->billingPeriod === 'P1W'
        && $trial->phases[0]->billingCycleCount === 1
        && $trial->phases[0]->recurrenceMode === SubscriptionRecurrenceMode::FiniteRecurring
        && $trial->regularPhase()?->priceAmountMicros === 24_900_000,
    'Offer phases must arrive in charge order, trial first.',
);

// iOS 26.4+: up-front and monthly billing plans of a 12-month commitment.
$ios = $catalog($fixture('ios-products'));
[$upFront, $monthly] = $ios[0]->offers;
$assert($ios[0]->price === 'R$ 199,90' && $ios[0]->offerToken === '' && count($ios[0]->offers) === 2, 'The iOS product keeps its display price and lists its billing plans.');
$assert(
    $upFront->billingPlan === SubscriptionBillingPlan::UpFront
        && $upFront->phases[0]->billingPeriod === 'P1W'
        && $upFront->regularPhase()?->billingPeriod === 'P1Y'
        && $upFront->commitment?->priceAmountMicros === 199_900_000,
    'The up-front plan must keep its introductory phase and commitment.',
);
$assert(
    $monthly->billingPlan === SubscriptionBillingPlan::Monthly
        && $monthly->installment === null
        && $monthly->regularPhase()?->formattedPrice === 'R$ 19,90'
        && $monthly->regularPhase()->billingPeriod === 'P1M'
        && $monthly->commitment?->formattedPrice === 'R$ 238,80'
        && $monthly->commitment->priceAmountMicros === 238_800_000
        && $monthly->commitment->priceCurrencyCode === 'BRL'
        && $monthly->commitment->period === 'P1Y',
    'The monthly plan must carry the 12-month commitment.',
);
$assert(
    $ios[1]->offers[0]->billingPlan === null
        && $ios[1]->offers[0]->phases[0]->billingCycleCount === 3
        && $ios[1]->offers[0]->phases[0]->recurrenceMode === SubscriptionRecurrenceMode::FiniteRecurring,
    'A product without billing plans lists its own price, introductory phase first.',
);

// Malformed rows never throw: unknown values fall back, non-arrays are skipped.
$odd = $catalog('[{"id":"pro","offers":[{"phases":[{"recurrenceMode":9,"billingCycleCount":-1}],"billingPlan":7,"tags":[1,"x"]},"junk"]},"junk"]');
$assert(
    count($odd) === 1
        && count($odd[0]->offers) === 1
        && $odd[0]->offers[0]->billingPlan === null
        && $odd[0]->offers[0]->tags === ['x']
        && $odd[0]->offers[0]->phases[0]->recurrenceMode === SubscriptionRecurrenceMode::InfiniteRecurring
        && $odd[0]->offers[0]->phases[0]->billingCycleCount === 0,
    'Malformed offers must decode to safe defaults.',
);
$failedCatalog = null;
$request = $subscriptions->products(['pro'], static function (array $products) use (&$failedCatalog): void {
    $failedCatalog = $products;
});
Runtime::dispatchModuleResult($request, ModuleResultStatus::Failure->value, 'Billing unavailable');
$assert($failedCatalog === [], 'A failed catalog query must complete with no products.');

// purchase(): the 0.2 call shape, then the billing plan and purchaseOffer().
$bought = null;
$request = $subscriptions->purchase('pro', static function (SubscriptionTransaction $transaction) use (&$bought): void {
    $bought = $transaction;
});
$assert(Wire::decodeMap($lastCall()['payload']) === $sorted(['productId' => 'pro', 'offerToken' => '', 'billingPlan' => 0]), 'purchase($id) must not ask for a billing plan.');
Runtime::dispatchModuleResult($request, ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro', 'transactionId' => '42', 'verification' => 'jws', 'state' => 1]));
$assert($bought instanceof SubscriptionTransaction && $bought->state === SubscriptionPurchaseState::Purchased && $bought->transactionIdentifier === '42' && $bought->message === null, 'A purchase must decode the transaction.');

$subscriptions->purchaseOffer($ios[0], $monthly, static fn () => null);
$assert(Wire::decodeMap($lastCall()['payload']) === $sorted(['productId' => 'pro.yearly', 'offerToken' => '', 'billingPlan' => 2]), 'purchaseOffer() must ask iOS for the monthly plan.');
$subscriptions->purchaseOffer($android[0], $installments, static fn () => null);
$assert(Wire::decodeMap($lastCall()['payload']) === $sorted(['productId' => 'pro', 'offerToken' => 'token-annual-installments', 'billingPlan' => 0]), 'purchaseOffer() must pass the Play offer token.');

$failed = null;
$request = $subscriptions->purchase('pro', static function (SubscriptionTransaction $transaction) use (&$failed): void {
    $failed = $transaction;
}, billingPlan: SubscriptionBillingPlan::Monthly);
Runtime::dispatchModuleResult($request, ModuleResultStatus::Failure->value, 'Billing plans need iOS 26.4 or later.');
$assert(
    $failed instanceof SubscriptionTransaction
        && $failed->state === SubscriptionPurchaseState::Failed
        && $failed->productIdentifier === 'pro'
        && $failed->message === 'Billing plans need iOS 26.4 or later.',
    'A failed purchase must complete as Failed with the host message.',
);
try {
    $subscriptions->purchase('pro', static fn () => null, str_repeat('t', 4097));
    $assert(false, 'Oversized offer tokens must be rejected.');
} catch (InvalidArgumentException) {
    $assert(true, '');
}

// restore(): unknown states do not throw.
$restored = null;
$request = $subscriptions->restore(static function (array $transactions) use (&$restored): void {
    $restored = $transactions;
});
Runtime::dispatchModuleResult($request, ModuleResultStatus::Success->value, Wire::map(['json' => '[{"productId":"pro","transactionId":"1","verification":"v","state":5},{"productId":"pro","transactionId":"2","verification":"v","state":99}]']));
$assert(
    is_array($restored)
        && $restored[0]->state === SubscriptionPurchaseState::Revoked
        && $restored[1]->state === SubscriptionPurchaseState::Failed,
    'restore() must map unknown states to Failed.',
);

// onTransactionUpdate(): watch, then each update re-arms the next read.
$updates = [];
$listener = $subscriptions->onTransactionUpdate(static function (SubscriptionTransaction $transaction) use (&$updates): void {
    $updates[] = [$transaction->transactionIdentifier, $transaction->state];
});
$watch = $lastCall();
$assert($watch['method'] === 'watch' && Wire::decodeMap($watch['payload']) === [], 'onTransactionUpdate() must open a native watch.');
Runtime::dispatchModuleResult($watch['requestId'], ModuleResultStatus::Success->value, Wire::map(['subscription' => 7]));
$next = $lastCall();
$assert($next['method'] === 'next' && Wire::decodeMap($next['payload']) === ['subscription' => 7], 'The watch must read its first update.');
Runtime::dispatchModuleResult($next['requestId'], ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro.yearly', 'transactionId' => '1001', 'verification' => 'jws', 'state' => 1]));
$secondNext = $lastCall();
$assert($updates === [['1001', SubscriptionPurchaseState::Purchased]] && $secondNext['method'] === 'next' && $secondNext['requestId'] !== $next['requestId'], 'A renewal must reach the listener and re-arm the next read.');
Runtime::dispatchModuleResult($secondNext['requestId'], ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro.yearly', 'transactionId' => '1001', 'verification' => 'jws', 'state' => 5]));
$assert($updates[1] === ['1001', SubscriptionPurchaseState::Revoked], 'A refund must arrive as Revoked.');
$thirdNext = $lastCall();
$subscriptions->stopTransactionUpdates($listener);
$assert($lastCall()['method'] === 'stop' && Wire::decodeMap($lastCall()['payload']) === ['subscription' => 7], 'stopTransactionUpdates() must stop the native watch.');
Runtime::dispatchModuleResult($thirdNext['requestId'], ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro', 'transactionId' => '9', 'verification' => 'v', 'state' => 1]));
$assert(count($updates) === 2, 'A stopped listener must ignore late updates.');

$late = $subscriptions->onTransactionUpdate(static fn () => null);
$lateWatch = $lastCall();
$subscriptions->stopTransactionUpdates($late);
Runtime::dispatchModuleResult($lateWatch['requestId'], ModuleResultStatus::Success->value, Wire::map(['subscription' => 9]));
$assert($lastCall()['method'] === 'stop' && Wire::decodeMap($lastCall()['payload']) === ['subscription' => 9], 'A listener stopped before the native answer must stop the late watch.');

$closed = $subscriptions->onTransactionUpdate(static fn () => null);
Runtime::dispatchModuleResult($lastCall()['requestId'], ModuleResultStatus::Success->value, Wire::map(['subscription' => 11]));
$closedNext = $lastCall();
Runtime::dispatchModuleResult($closedNext['requestId'], ModuleResultStatus::Failure->value, 'Observation stopped');
$assert($lastCall() === $closedNext, 'A channel closed by the host must not re-arm.');
$subscriptions->stopTransactionUpdates($closed);
$assert($lastCall() === $closedNext, 'Stopping a listener the host already closed must not call the host.');

// A listener that throws (its server call failed) must keep receiving updates.
$received = [];
$throwing = $subscriptions->onTransactionUpdate(static function (SubscriptionTransaction $transaction) use (&$received): void {
    $received[] = $transaction->transactionIdentifier;
    if (count($received) === 1) {
        throw new RuntimeException('server verify failed');
    }
});
Runtime::dispatchModuleResult($lastCall()['requestId'], ModuleResultStatus::Success->value, Wire::map(['subscription' => 21]));
$firstRead = $lastCall();
$errorsBefore = count(TestDiagnostics::$messages);
Runtime::dispatchModuleResult($firstRead['requestId'], ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro', 'transactionId' => 'A', 'verification' => 'v', 'state' => 1]));
$reArmed = $lastCall();
$assert(
    $reArmed['method'] === 'next' && $reArmed['requestId'] !== $firstRead['requestId'] && Wire::decodeMap($reArmed['payload']) === ['subscription' => 21],
    'A listener that throws must still re-arm the next read.',
);
$assert(
    count(TestDiagnostics::$messages) === $errorsBefore + 1 && str_contains(end(TestDiagnostics::$messages), 'server verify failed'),
    'The listener exception must still be reported as a module error.',
);
Runtime::dispatchModuleResult($reArmed['requestId'], ModuleResultStatus::Success->value, Wire::map(['productId' => 'pro', 'transactionId' => 'B', 'verification' => 'v', 'state' => 1]));
$assert($received === ['A', 'B'], 'The update after a throwing call must reach the listener.');
$subscriptions->stopTransactionUpdates($throwing);

// A watch the platform cannot start reaches $onError, or a module error without it.
// (The harness never boots a screen, so a callback that returns also logs
// "not booted"; count only the start failures.)
$startFailures = static fn (): int => count(array_filter(TestDiagnostics::$messages, static fn (string $m): bool => str_contains($m, 'Subscription updates failed to start')));
$startErrors = [];
$subscriptions->onTransactionUpdate(static fn () => null, static function (string $reason) use (&$startErrors): void {
    $startErrors[] = $reason;
});
$failedWatch = $lastCall();
$failuresBefore = $startFailures();
Runtime::dispatchModuleResult($failedWatch['requestId'], ModuleResultStatus::Failure->value, 'Unknown method watch');
$assert(
    count($startErrors) === 1 && str_contains($startErrors[0], 'Unknown method watch') && $startFailures() === $failuresBefore && $lastCall() === $failedWatch,
    'A watch that fails to start must call $onError once, without a module error or a read.',
);
$subscriptions->onTransactionUpdate(static fn () => null);
Runtime::dispatchModuleResult($lastCall()['requestId'], ModuleResultStatus::Failure->value, 'Unknown method watch');
$assert(
    $startFailures() === $failuresBefore + 1,
    'Without $onError, a watch that fails to start must be reported as a module error.',
);

echo "pam-native-subscriptions: {$tests} assertions passed\n";
