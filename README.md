<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/banner-dark.svg">
  <img src=".github/assets/banner-light.svg" width="880" alt="pam-native-subscriptions: StoreKit 2 and Google Play Billing subscriptions for PAM Native.">
</picture>

**Store subscriptions with typed entitlements and verified lifecycle events.**<br>
Query products, purchase, restore and acknowledge through StoreKit 2 and Google Play Billing.

[![Packagist](https://img.shields.io/packagist/v/pushinbr/pam-native-subscriptions?label=packagist&color=f53003)](https://packagist.org/packages/pushinbr/pam-native-subscriptions)
[![Latest release](https://img.shields.io/github/v/release/push-in/pam-native-subscriptions?label=release&color=e3a008)](https://github.com/push-in/pam-native-subscriptions/releases/latest)
![PHP 8.5](https://img.shields.io/badge/php-8.5-777bb4)
[![CI](https://img.shields.io/github/actions/workflow/status/push-in/pam-native-subscriptions/ci.yml?branch=main&label=ci)](https://github.com/push-in/pam-native-subscriptions/actions/workflows/ci.yml)
[![License](https://img.shields.io/github/license/push-in/pam-native-subscriptions?color=1f6feb)](LICENSE)

[Install](#install) · [Load and purchase](#quick-example) · [Offers](#offers) · [Updates](#transaction-updates) · [Platforms](#platform-support) · [Production](#production-rules) · [Docs](#docs) · [Issues](https://github.com/push-in/pam-native-subscriptions/issues)

</div>

<a id="install"></a>
## <picture><img src=".github/assets/icons/terminal.svg" width="22" height="22" alt=""></picture> Install

Inside a PAM Native project, add only this capability:

```sh
pam composer require pushinbr/pam-native-subscriptions
pam doctor --fix
```

New to PAM? Create a project with `pam init my-app --template native` (see the [PAM Native overview](https://pamphp.com/native/overview/)), then come back here. Composer owns the manifest and the lockfile; `pam composer` runs it on PAM's verified PHP runtime.

<a id="quick-example"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Load and purchase

```php
<?php

declare(strict_types=1);

use Pam\Native\Subscriptions\Subscriptions;

$subscriptions = new Subscriptions();
$subscriptions->products(['pro.monthly'], function (array $products) use ($subscriptions): void {
    $product = $products[0] ?? null;
    if ($product === null) {
        return; // the store knows none of these IDs
    }

    $subscriptions->purchase(
        $product->identifier,
        fn ($transaction) => sendToYourBackend($transaction->verification),
        $product->offerToken,
        // The signed-in user's UUID from your server (see Production rules).
        accountToken: yourStoreAccountToken(),
    );
}, onError: function (string $reason): void {
    // The store could not answer (offline, billing unavailable): offer a retry.
    error_log($reason);
});
```

The purchase result distinguishes purchased, pending, cancelled and failed states through `SubscriptionPurchaseState`. Only one purchase runs at a time: a `purchase()` while another one's store sheet is open completes as `Failed` on Android (`Another purchase is in progress.`), and the first one still gets its answer. `products()` and `restore()` take an optional `onError`; without it, a store error completes with an empty list, as in 0.2.1, which looks the same as no products or no subscriptions. Use `restore()` during account recovery and after sign-in on a new device, and `acknowledge()` for Google Play purchases after your server verified them.

Never grant durable entitlement from the device callback alone. Send `verification` (a signed JWS on iOS, a Play purchase token on Android) to your backend, validate it with the App Store Server API or Google Play Developer API, persist the entitlement, then acknowledge Google Play purchases.

<a id="platform-support"></a>
## <picture><img src=".github/assets/icons/grid.svg" width="22" height="22" alt=""></picture> Platform support

| Platform | Support | Notes |
| --- | --- | --- |
| Android | API 26+ | Google Play Billing 9.1.0 |
| iOS | 15.0+ | StoreKit 2; billing plans need iOS 26.4+ and an app built with Xcode 26.5+ |
| PAM Native | 1.46.0 to < 2.0.0 | From `pam-native.plugin.json`; PHP 8.5+ |

<a id="requirements"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Requirements

The plugin declares no Android permissions and no iOS usage descriptions. Configure matching product identifiers in App Store Connect and Google Play Console before querying the catalog, and run a server that verifies transactions with Apple or Google.

Platform SDKs, credentials, entitlements, physical hardware and store configuration remain application responsibilities.

<a id="what-you-can-build"></a>
## <picture><img src=".github/assets/icons/sparkle.svg" width="22" height="22" alt=""></picture> What you can build

- Premium plans and feature entitlements
- Trials, upgrades and restores
- Subscription-aware offline access

| | |
| --- | --- |
| **Native path** | Google Play Billing · StoreKit 2 |
| **Application model** | Composer package + generated native integration |
| **Design rule** | Independent module; no feed, vertical or application template bundled |

<a id="api-guide"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> API guide

| API | Responsibility |
| --- | --- |
| `Subscriptions` | Load products, purchase, restore, acknowledge, and listen to transaction updates. |
| `SubscriptionProduct` | Read normalized product, price, and offer metadata. |
| `SubscriptionOffer` | One way to buy: pricing phases, Play installments or an App Store billing plan. |
| `SubscriptionPricingPhase` | Price, micros, currency, ISO 8601 period, cycles and `SubscriptionRecurrenceMode`. |
| `SubscriptionInstallment` | Google Play installment commitment (number of monthly payments). |
| `SubscriptionCommitment` | App Store billing plan commitment (total and period). |
| `SubscriptionBillingPlan` | App Store `UpFront` or `Monthly` plan (iOS 26.4+). |
| `SubscriptionTransaction` | Receive store verification material and the purchase's `accountToken`. |
| `SubscriptionPurchaseState` | Handle purchased, pending, cancelled, failed, and revoked states. |

All coded states, kinds, and variants are sequential integer-backed enums. Use enum cases in application code; do not depend on raw wire numbers.

<a id="offers"></a>
## <picture><img src=".github/assets/icons/code.svg" width="22" height="22" alt=""></picture> Offers, installments and billing plans

Each `SubscriptionProduct` lists its `offers`. An offer has its pricing `phases` in charge order (a free trial or an introductory price first, the regular price last) and, depending on the store:

- **Google Play installments** (`installment`): the user commits to monthly payments, for example 12 payments of R$ 19,90 for a yearly plan. Play sells installment subscriptions only in Brazil, France, Italy and Spain. Google Play returns one product per base plan or offer, as before, so `offers` holds that row's offer.
- **App Store billing plans** (`billingPlan`, `commitment`, iOS 26.4+): a yearly subscription can also be paid monthly during a 12-month commitment, in every storefront except the United States and Singapore. The App Store returns one product, and `offers` lists its `UpFront` and `Monthly` plans. On older iOS, or in an app built without the iOS 26.5 SDK, the product has one offer with its own price.

```php
$subscriptions->products(['pro.yearly'], function (array $products) use ($subscriptions): void {
    foreach ($products as $product) {
        foreach ($product->offers as $offer) {
            $price = $offer->regularPhase()?->formattedPrice;
            $label = match (true) {
                $offer->installment !== null => "{$offer->installment->commitmentPaymentsCount}x {$price}",
                $offer->commitment !== null => "{$price} ({$offer->commitment->formattedPrice} for {$offer->commitment->period})",
                default => (string) $price,
            };
            // Show $label; when the user picks this offer:
            // $subscriptions->purchaseOffer($product, $offer, fn ($transaction) => sendToYourBackend($transaction->verification));
        }
    }
});
```

`purchaseOffer()` passes the Play `offerToken` or the App Store `billingPlan` for you. On Google Play, `purchase()` without an `offerToken` buys the product's only offer; when it has more than one (a base plan and a trial, or two base plans), the purchase completes as `Failed` with the offers to pick from, instead of buying whichever one Play lists first. With `purchase()`, pass `billingPlan: SubscriptionBillingPlan::Monthly` yourself; on a device or build that cannot sell the monthly plan the purchase completes as `Failed` with the reason, and never falls back to the up-front price. Show the commitment next to the price before the purchase; the store sheet shows it again. On the App Store, the signed transaction your server verifies carries the plan (`billingPlanType`, `commitmentInfo`).

<a id="transaction-updates"></a>
## <picture><img src=".github/assets/icons/sparkle.svg" width="22" height="22" alt=""></picture> Transaction updates

Some transactions do not answer a `purchase()` call: each monthly payment of an App Store billing plan, renewals, refunds and revocations (`SubscriptionPurchaseState::Revoked`), a purchase finished on another device, and a Google Play purchase that leaves the pending state. Listen to them once, early in the app:

```php
$listener = $subscriptions->onTransactionUpdate(
    function ($transaction): void {
        sendToYourBackend($transaction->verification); // verify, update the entitlement, then acknowledge()
    },
    onError: function (string $reason): void {
        // The platform could not start the updates (for example, an app on an older PAM Native host).
        error_log($reason);
    },
);
// $subscriptions->stopTransactionUpdates($listener);
```

If the listener throws (your backend was unreachable, say), the exception is reported as a module error and the next update still arrives; `restore()` at the next sign-in recovers the one that failed. Without `onError`, a start failure is reported as a module error too, which your code cannot catch around `onTransactionUpdate()`.

On iOS the plugin listens to `Transaction.updates` from app start, so the last four updates that arrive before the first listener are delivered to it. On Google Play, the first listener also gets the purchases that completed while the app was not running and are not acknowledged yet (a pending payment that cleared, a purchase from the Play Store): Play refunds a purchase that is not acknowledged within three days. A purchase of another product that completes while the store sheet is open is an update too, not the answer to that `purchase()`. Google Play does not report renewals to the device: use Real-time developer notifications on your server for them. The same purchase can therefore reach your app twice, as the `purchase()` result and again as an update until it is acknowledged, so make the server step idempotent: key it on the purchase token or transaction ID. Updates are a live signal; your server and `restore()` remain the source of truth.

<a id="production-rules"></a>
## <picture><img src=".github/assets/icons/shield.svg" width="22" height="22" alt=""></picture> Production rules

- Verify every transaction with Apple or Google on your server.
- Tie each purchase to the signed-in account. `verification` is a bearer receipt: anyone holding a valid one can send it from another account of your app, and Apple and Google will still say it is genuine and active. To refuse that:
  - give each user a random UUID kept on your server (never an email or a raw user ID) and pass it as `accountToken` to `purchase()` or `purchaseOffer()`. It becomes the App Store `appAccountToken` and the Google Play obfuscated account ID;
  - on the server, check that the token in the store's signed answer (`appAccountToken` in the App Store Server API transaction, `externalAccountIdentifiers.obfuscatedExternalAccountId` in the Play Developer API `purchases.subscriptionsv2`) is the one of the session's user. Compare case-insensitively;
  - store the original transaction ID (App Store) or the purchase token (Play, following `linkedPurchaseToken` on upgrades and resubscriptions) as unique per account, and refuse it from a second account.
- Persist entitlement server-side and reconcile it at sign-in.
- Acknowledge Google Play only after successful server verification.
- Run `pam doctor`, `pam test`, and a signed release build on every supported platform.
- Exercise denial, cancellation, backgrounding, process restart, and offline behavior before release.

Security vulnerabilities should be reported through the repository security policy or GitHub private vulnerability reporting, not a public issue.

<a id="troubleshooting"></a>
## <picture><img src=".github/assets/icons/terminal.svg" width="22" height="22" alt=""></picture> Troubleshooting

- **Products are empty:** pass `onError` to tell a store error from unknown identifiers, then verify identifiers, store availability, agreements, and test account.
- **Android purchase fails with "This subscription has N offers":** pass the `offerToken` of the offer the user picked, or use `purchaseOffer()`.
- **Purchase remains pending:** preserve state and wait for store resolution.
- **Restore finds nothing:** verify the signed-in store account and server entitlement mapping.
- **Native integration is stale:** run `pam doctor --fix`, rebuild the native host, and inspect the first reported diagnostic.

<a id="docs"></a>
## <picture><img src=".github/assets/icons/book.svg" width="22" height="22" alt=""></picture> Docs

- [PAM Native overview](https://pamphp.com/native/overview/)
- [Plugin and native capability model](https://pamphp.com/native/plugins/)
- [PAM introduction](https://pamphp.com/introduction/)
- [Changelog](CHANGELOG.md)
- [Report an issue](https://github.com/push-in/pam-native-subscriptions/issues)

<a id="pam-ecosystem"></a>
## <picture><img src=".github/assets/icons/plug.svg" width="22" height="22" alt=""></picture> Part of the PAM ecosystem

<p align="center"><picture>
  <source media="(prefers-color-scheme: dark)" srcset=".github/assets/pam-wordmark-dark.svg">
  <img src=".github/assets/pam-wordmark-light.svg" height="56" alt="PAM">
</picture></p>

PAM runs PHP natively on servers, desktops and phones. This repository is one piece of it.

| [**PAM**](https://github.com/push-in/pam) | [**PAM Desktop**](https://github.com/push-in/pam-desktop) | [**PAM Native**](https://github.com/push-in/pam-native) | [**Ecosystem**](https://github.com/push-in/pam#ecosystem) |
| --- | --- | --- | --- |
| the runtime and CLI | native desktop apps in PHP | native Android and iOS apps in PHP | every official package and plugin |

<sub>Docs: [pamphp.com](https://pamphp.com/introduction/) · [Issues](https://github.com/push-in/pam-native-subscriptions/issues)</sub>

<p align="center"><sub><a href="LICENSE">Apache License 2.0</a> · Made in Brazil by Pushin</sub></p>
