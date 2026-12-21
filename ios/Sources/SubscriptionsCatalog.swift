import Foundation

/// The `products` wire rows, kept free of StoreKit types so they are checked
/// against the same recorded payloads as the PHP and Kotlin contracts.
enum CatalogPeriodUnit: String {
    case day = "D"
    case week = "W"
    case month = "M"
    case year = "Y"
}

struct CatalogPeriod: Equatable {
    let unit: CatalogPeriodUnit
    let value: Int

    /// ISO 8601 duration, as Google Play reports billing periods ("P1M").
    var iso: String { "P\(value)\(unit.rawValue)" }
}

/// Play Billing recurrence modes, shared with PHP's SubscriptionRecurrenceMode.
enum CatalogRecurrence: Int {
    case infinite = 1
    case finite = 2
    case once = 3
}

enum CatalogIntroductoryMode {
    case freeTrial
    case payAsYouGo
    case payUpFront
}

struct CatalogPhase: Equatable {
    let formattedPrice: String
    let price: Decimal
    let currency: String
    let period: CatalogPeriod
    let cycles: Int
    let recurrence: CatalogRecurrence

    /// The price that renews until the user cancels.
    static func regular(formattedPrice: String, price: Decimal, currency: String, period: CatalogPeriod) -> CatalogPhase {
        CatalogPhase(formattedPrice: formattedPrice, price: price, currency: currency, period: period, cycles: 0, recurrence: .infinite)
    }

    /// An App Store introductory offer in Play terms: a free trial or a
    /// pay-as-you-go price repeats `periodCount` times; a pay-up-front price is
    /// charged once for the whole duration.
    static func introductory(
        _ mode: CatalogIntroductoryMode,
        formattedPrice: String,
        price: Decimal,
        currency: String,
        period: CatalogPeriod,
        periodCount: Int
    ) -> CatalogPhase {
        switch mode {
        case .freeTrial, .payAsYouGo:
            return CatalogPhase(formattedPrice: formattedPrice, price: price, currency: currency, period: period, cycles: periodCount, recurrence: .finite)
        case .payUpFront:
            let whole = CatalogPeriod(unit: period.unit, value: period.value * max(1, periodCount))
            return CatalogPhase(formattedPrice: formattedPrice, price: price, currency: currency, period: whole, cycles: 1, recurrence: .once)
        }
    }
}

struct CatalogCommitment: Equatable {
    let formattedPrice: String
    let price: Decimal
    let currency: String
    let period: CatalogPeriod
}

struct CatalogOffer: Equatable {
    /// PHP's SubscriptionBillingPlan (1 up front, 2 monthly); nil when the product has no billing plans.
    let billingPlan: Int?
    let phases: [CatalogPhase]
    let commitment: CatalogCommitment?
}

enum SubscriptionsCatalog {
    static let upFront = 1
    static let monthly = 2

    static func row(id: String, title: String, description: String, price: String, offers: [CatalogOffer]) -> [String: Any] {
        [
            "id": id,
            "title": title,
            "description": description,
            "price": price,
            "offerToken": "",
            "offers": offers.map(offer),
        ]
    }

    /// Price × 1,000,000, rounded to the nearest micro.
    static func micros(_ price: Decimal) -> Int64 {
        var scaled = price * 1_000_000
        var rounded = Decimal()
        NSDecimalRound(&rounded, &scaled, 0, .plain)
        return NSDecimalNumber(decimal: rounded).int64Value
    }

    /// The purchase's `appAccountToken`: none for an empty value, and an
    /// error for anything that is not a UUID (PHP refuses it first; this
    /// keeps a malformed value from buying without the account binding).
    static func accountToken(_ text: String) throws -> UUID? {
        if text.isEmpty { return nil }
        guard let token = UUID(uuidString: text) else { throw InvalidAccountToken() }
        return token
    }

    /// Lowercase, as the App Store Server API reports `appAccountToken`.
    static func accountText(_ token: UUID?) -> String {
        token?.uuidString.lowercased() ?? ""
    }

    private static func offer(_ offer: CatalogOffer) -> [String: Any] {
        var value: [String: Any] = [
            "offerToken": "",
            "basePlanId": "",
            "offerId": "",
            "tags": [String](),
            "phases": offer.phases.map(phase),
        ]
        if let plan = offer.billingPlan {
            value["billingPlan"] = plan
        }
        if let commitment = offer.commitment {
            value["commitment"] = [
                "formattedPrice": commitment.formattedPrice,
                "priceAmountMicros": micros(commitment.price),
                "priceCurrencyCode": commitment.currency,
                "period": commitment.period.iso,
            ] as [String: Any]
        }
        return value
    }

    private static func phase(_ phase: CatalogPhase) -> [String: Any] {
        [
            "formattedPrice": phase.formattedPrice,
            "priceAmountMicros": micros(phase.price),
            "priceCurrencyCode": phase.currency,
            "billingPeriod": phase.period.iso,
            "billingCycleCount": phase.cycles,
            "recurrenceMode": phase.recurrence.rawValue,
        ]
    }
}

struct InvalidAccountToken: Error, CustomStringConvertible {
    var description: String { "The account token must be a UUID." }
}
