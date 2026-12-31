# Changelog

## Unreleased

- Products list their offers: pricing phases (price, micros, currency, ISO 8601 period,
  cycles and recurrence mode), Google Play installment commitments (`installment`) and,
  on iOS 26.4+, App Store billing plans with their commitment (`billingPlan`,
  `commitment`). `price` and `offerToken` keep their meaning, and Google Play still
  returns one product per base plan or offer.
- `purchase()` accepts `billingPlan` (`SubscriptionBillingPlan::Monthly` buys the App
  Store monthly plan; it fails with the reason on iOS below 26.4 or in an app built
  without the iOS 26.5 SDK), and `purchaseOffer()` buys an offer from the catalog.
- `onTransactionUpdate()` / `stopTransactionUpdates()`: App Store renewals (including
  each monthly payment of a billing plan), refunds and revocations (new
  `SubscriptionPurchaseState::Revoked`), purchases finished elsewhere, and Google Play
  purchases that leave the pending state. iOS listens to `Transaction.updates` from app
  start. A listener that throws keeps receiving the next updates, and an optional
  `onError` callback receives the reason when the platform cannot start them.
- Fix: a purchase that failed on the device never called the callback (the PHP side
  decoded the failure message as a wire map and reported "Wire payload is truncated.").
  It now completes as `Failed` with the store's message, and `restore()` maps unknown
  states to `Failed` instead of throwing.
- `purchase()` and `purchaseOffer()` accept `accountToken`, a UUID that ties the purchase
  to the signed-in account of the app: it is sent as the App Store `appAccountToken`
  and the Google Play obfuscated account ID, comes back on
  `SubscriptionTransaction::$accountToken` (purchase, `restore()` and updates), and lets
  the server refuse a receipt bought by another account. A value that is not a UUID
  throws `InvalidArgumentException` before reaching the store. The README's production
  rules now say how the server checks it and keeps each receipt unique per account.
- `products()` and `restore()` accept `onError`: a store error (offline, billing
  unavailable, the App Store sign-in dismissed) reaches it with the store's message
  instead of completing with an empty list. Without `onError` they behave as before.
- Android: a second `purchase()` while the store sheet is open completes as `Failed`
  (`Another purchase is in progress.`) instead of taking over the first one's
  callback, which then never ran. A purchase of another product that completes while
  the sheet is open (a pending payment that cleared) is a transaction update, not the
  answer to that `purchase()`. A purchase whose Play request throws (building the
  billing params, launching the sheet) completes as `Failed` with the error, and the
  next `purchase()` runs.
- Android: `purchase()` without an `offerToken` fails with the offers to pick from
  when the product has more than one, instead of buying the first one Play lists
  (possibly a trial or another base plan). A product with a single offer still buys it.
- Android: the first transaction update listener also gets the purchases that
  completed while the app was not running and are not acknowledged yet, which Play
  refunds after three days.
- Requires PAM Native 1.46.0 or later (plugin `WatchChannel`). Apps on older cores keep
  resolving 0.2.1.
- Android: standalone Gradle harness with JVM tests of the product rows and the update
  fan-out; the PHP, Kotlin and Swift tests check the same recorded store payloads in
  `tests/fixtures/`.

## 0.2.1 - 2026-12-08

- Installs with PAM Native 1.x: `pushinbr/pam-native` accepts `^0.8 || ^0.9 || ^0.10 || ^1.0`,
  and the plugin manifest accepts cores below 2.0.0. No code change since 0.2.0.

## 0.2.0 - 2026-08-23

- Supports PAM Native 0.8 on PHP 8.5.

## 0.1.0 - 2026-08-01

- Initial public release of the documented PAM Native package contract.
- Add bounded input validation, sequential integer protocol enums, automated
  package tests, and PHP 8.4/8.5 continuous integration.

