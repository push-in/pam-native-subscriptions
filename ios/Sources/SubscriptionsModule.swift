import Foundation
import PamNative
import StoreKit

public final class SubscriptionsModule: NativeModule, ClosableNativeModule, @unchecked Sendable {
    private let updates: TransactionUpdates
    private let listener: Task<Void, Never>

    /// Listens to `Transaction.updates` from registration (app start), as
    /// StoreKit asks: renewals, refunds and purchases made elsewhere arrive
    /// there, including the monthly payments of a billing plan.
    public init() {
        let updates = TransactionUpdates()
        self.updates = updates
        listener = Task.detached(priority: .utility) {
            for await result in Transaction.updates {
                guard case .verified(let transaction) = result,
                      let payload = try? WireMap.encode(SubscriptionsModule.transactionMap(
                          transaction,
                          jws: result.jwsRepresentation,
                          state: transaction.revocationDate == nil ? SubscriptionsModule.purchased : SubscriptionsModule.revoked
                      ))
                else { continue }
                updates.offer(payload)
            }
        }
    }

    deinit {
        listener.cancel()
    }

    public func invoke(method: String, payload: Data, completion: @escaping ModuleCompletion) {
        do {
            let values = try WireMap.decode(payload)
            switch method {
            case "products": products(values, completion)
            case "purchase": purchase(values, completion)
            case "restore": restore(completion)
            case "acknowledge": acknowledge(values, completion)
            case "watch": success(["subscription": .integer(Int64(updates.watch()))], completion)
            case "next": updates.next(Int(values.integer("subscription")), completion)
            case "stop":
                updates.stop(Int(values.integer("subscription")))
                success([:], completion)
            default: failure("Unknown method: \(method)", completion)
            }
        } catch {
            failure(String(describing: error), completion)
        }
    }

    public func close() {
        listener.cancel()
        updates.close()
    }

    private func products(_ values: [String: WireValue], _ completion: @escaping ModuleCompletion) {
        Task {
            do {
                let ids = try JSONDecoder().decode([String].self, from: Data(try values.text("ids").utf8))
                var rows: [[String: Any]] = []
                for product in try await Product.products(for: ids) {
                    rows.append(SubscriptionsCatalog.row(
                        id: product.id,
                        title: product.displayName,
                        description: product.description,
                        price: product.displayPrice,
                        offers: await Self.offers(of: product)
                    ))
                }
                let json = String(decoding: try JSONSerialization.data(withJSONObject: rows), as: UTF8.self)
                success(["json": .text(json)], completion)
            } catch {
                failure(String(describing: error), completion)
            }
        }
    }

    private func purchase(_ values: [String: WireValue], _ completion: @escaping ModuleCompletion) {
        Task {
            do {
                let id = try values.text("productId")
                var options = try Self.purchaseOptions(billingPlan: values.integer("billingPlan"))
                if let account = try SubscriptionsCatalog.accountToken(values.optionalText("accountToken")) {
                    options.insert(.appAccountToken(account))
                }
                guard let product = try await Product.products(for: [id]).first else {
                    throw StoreError.notFound
                }
                switch try await product.purchase(options: options) {
                case .success(let verification):
                    switch verification {
                    case .verified(let transaction):
                        success(Self.transactionMap(transaction, jws: verification.jwsRepresentation, state: Self.purchased), completion)
                    case .unverified(_, let error):
                        failure(error.localizedDescription, completion)
                    }
                case .pending:
                    success(Self.emptyTransaction(id, state: Self.pending), completion)
                case .userCancelled:
                    success(Self.emptyTransaction(id, state: Self.cancelled), completion)
                @unknown default:
                    failure("Unknown StoreKit purchase result.", completion)
                }
            } catch {
                failure(String(describing: error), completion)
            }
        }
    }

    private func restore(_ completion: @escaping ModuleCompletion) {
        Task {
            do {
                try await AppStore.sync()
                var rows: [[String: Any]] = []
                for await entitlement in Transaction.currentEntitlements {
                    if case .verified(let transaction) = entitlement {
                        rows.append([
                            "productId": transaction.productID,
                            "transactionId": String(transaction.id),
                            "verification": entitlement.jwsRepresentation,
                            "state": Self.purchased,
                            "accountToken": SubscriptionsCatalog.accountText(transaction.appAccountToken),
                        ])
                    }
                }
                let json = String(decoding: try JSONSerialization.data(withJSONObject: rows), as: UTF8.self)
                success(["json": .text(json)], completion)
            } catch {
                failure(String(describing: error), completion)
            }
        }
    }

    private func acknowledge(_ values: [String: WireValue], _ completion: @escaping ModuleCompletion) {
        Task {
            do {
                let id = try values.text("transactionId")
                for await result in Transaction.unfinished {
                    if case .verified(let transaction) = result, String(transaction.id) == id {
                        await transaction.finish()
                        success([:], completion)
                        return
                    }
                }
                throw StoreError.notFound
            } catch {
                failure(String(describing: error), completion)
            }
        }
    }

    // MARK: - Offers

    private static func offers(of product: Product) async -> [CatalogOffer] {
        guard let subscription = product.subscription else { return [] }
        let currency = product.priceFormatStyle.currencyCode
        let eligible = await subscription.isEligibleForIntroOffer
        #if compiler(>=6.3.2)
        if #available(iOS 26.4, *) {
            let plans: [CatalogOffer] = subscription.pricingTerms.compactMap { terms in
                guard let plan = billingPlan(terms.billingPlanType) else { return nil }
                let introductory = eligible
                    ? terms.subscriptionOffers.first { $0.type == .introductory }.flatMap { introductoryPhase($0, currency: currency) }
                    : nil
                let regular = CatalogPhase.regular(
                    formattedPrice: terms.billingDisplayPrice,
                    price: terms.billingPrice,
                    currency: currency,
                    period: period(terms.billingPeriod)
                )
                return CatalogOffer(
                    billingPlan: plan,
                    phases: [introductory].compactMap { $0 } + [regular],
                    commitment: CatalogCommitment(
                        formattedPrice: terms.commitmentInfo.displayPrice,
                        price: terms.commitmentInfo.price,
                        currency: currency,
                        period: period(terms.commitmentInfo.period)
                    )
                )
            }
            if !plans.isEmpty {
                return plans
            }
        }
        #endif
        let introductory = eligible ? subscription.introductoryOffer.flatMap { introductoryPhase($0, currency: currency) } : nil
        let regular = CatalogPhase.regular(
            formattedPrice: product.displayPrice,
            price: product.price,
            currency: currency,
            period: period(subscription.subscriptionPeriod)
        )
        return [CatalogOffer(billingPlan: nil, phases: [introductory].compactMap { $0 } + [regular], commitment: nil)]
    }

    #if compiler(>=6.3.2)
    @available(iOS 26.4, *)
    private static func billingPlan(_ type: Product.SubscriptionInfo.BillingPlanType) -> Int? {
        if type == .upFront { return SubscriptionsCatalog.upFront }
        if type == .monthly { return SubscriptionsCatalog.monthly }
        return nil
    }
    #endif

    private static func introductoryPhase(_ offer: Product.SubscriptionOffer, currency: String) -> CatalogPhase? {
        let mode: CatalogIntroductoryMode
        if offer.paymentMode == .freeTrial {
            mode = .freeTrial
        } else if offer.paymentMode == .payAsYouGo {
            mode = .payAsYouGo
        } else if offer.paymentMode == .payUpFront {
            mode = .payUpFront
        } else {
            return nil
        }
        return .introductory(
            mode,
            formattedPrice: offer.displayPrice,
            price: offer.price,
            currency: currency,
            period: period(offer.period),
            periodCount: offer.periodCount
        )
    }

    private static func period(_ period: Product.SubscriptionPeriod) -> CatalogPeriod {
        switch period.unit {
        case .day: return CatalogPeriod(unit: .day, value: period.value)
        case .week: return CatalogPeriod(unit: .week, value: period.value)
        case .month: return CatalogPeriod(unit: .month, value: period.value)
        case .year: return CatalogPeriod(unit: .year, value: period.value)
        @unknown default: return CatalogPeriod(unit: .day, value: period.value)
        }
    }

    /// Up front is StoreKit's default plan, so asking for it works on any iOS.
    /// Monthly needs the iOS 26.5 SDK (Xcode 26.5, Swift 6.3.2) and iOS 26.4;
    /// without them the purchase fails instead of silently buying up front.
    private static func purchaseOptions(billingPlan: Int64) throws -> Set<Product.PurchaseOption> {
        guard billingPlan == Int64(SubscriptionsCatalog.upFront) || billingPlan == Int64(SubscriptionsCatalog.monthly) else {
            return []
        }
        #if compiler(>=6.3.2)
        if #available(iOS 26.4, *) {
            return [.billingPlanType(billingPlan == Int64(SubscriptionsCatalog.monthly) ? .monthly : .upFront)]
        }
        if billingPlan == Int64(SubscriptionsCatalog.monthly) {
            throw PurchaseFailure("Billing plans need iOS 26.4 or later.")
        }
        return []
        #else
        if billingPlan == Int64(SubscriptionsCatalog.monthly) {
            throw PurchaseFailure("Billing plans need an app built with Xcode 26.5 or later.")
        }
        return []
        #endif
    }

    // MARK: - Wire

    private static let purchased: Int64 = 1
    private static let pending: Int64 = 2
    private static let cancelled: Int64 = 3
    private static let revoked: Int64 = 5

    private static func transactionMap(_ transaction: Transaction, jws: String, state: Int64) -> [String: WireValue] {
        [
            "productId": .text(transaction.productID),
            "transactionId": .text(String(transaction.id)),
            "verification": .text(jws),
            "state": .integer(state),
            "accountToken": .text(SubscriptionsCatalog.accountText(transaction.appAccountToken)),
        ]
    }

    private static func emptyTransaction(_ productId: String, state: Int64) -> [String: WireValue] {
        ["productId": .text(productId), "transactionId": .text(""), "verification": .text(""), "state": .integer(state)]
    }

    private func success(_ values: [String: WireValue], _ completion: ModuleCompletion) {
        do {
            completion(.success, try WireMap.encode(values))
        } catch {
            failure(String(describing: error), completion)
        }
    }

    private func failure(_ message: String, _ completion: ModuleCompletion) {
        completion(.failure, Data(message.prefix(1024).utf8))
    }
}

private enum StoreError: Error {
    case notFound
}

private struct PurchaseFailure: Error, CustomStringConvertible {
    let description: String

    init(_ description: String) {
        self.description = description
    }
}

private extension Dictionary where Key == String, Value == WireValue {
    func text(_ key: String) throws -> String {
        guard case let .text(value)? = self[key] else { throw StoreError.notFound }
        return value
    }

    func optionalText(_ key: String) -> String {
        if case let .text(value)? = self[key] { return value }
        return ""
    }

    func integer(_ key: String) -> Int64 {
        if case let .integer(value)? = self[key] { return value }
        return 0
    }
}
