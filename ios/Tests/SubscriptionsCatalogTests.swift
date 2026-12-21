import Foundation
import XCTest
import PamNative
// Generated plugin target: PamPlugin<index>Pushinbr<Package> (index = plugin order).
@testable import PamPlugin0PushinbrPamNativeSubscriptions

/// The StoreKit-free half of the module: the same recorded rows as
/// tests/fixtures/ios-products.json (PHP decodes them in tests/run.php).
final class SubscriptionsCatalogTests: XCTestCase {
    func testRowsMatchTheRecordedAppStorePayload() throws {
        let fixture = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .appendingPathComponent("../../tests/fixtures/ios-products.json")
        let expected = try JSONSerialization.jsonObject(with: Data(contentsOf: fixture)) as? NSArray
        let rows = SubscriptionsCatalogFixture.rows() as NSArray

        XCTAssertEqual(rows, expected)
    }

    func testMicrosRoundToTheNearestMicro() {
        XCTAssertEqual(SubscriptionsCatalog.micros(Decimal(string: "19.90")!), 19_900_000)
        XCTAssertEqual(SubscriptionsCatalog.micros(Decimal(string: "0.0000005")!), 1)
        XCTAssertEqual(SubscriptionsCatalog.micros(0), 0)
    }

    func testPayUpFrontIsOneChargeForTheWholeDuration() {
        let phase = CatalogPhase.introductory(
            .payUpFront,
            formattedPrice: "R$ 29,90",
            price: Decimal(string: "29.90")!,
            currency: "BRL",
            period: CatalogPeriod(unit: .month, value: 1),
            periodCount: 3
        )

        XCTAssertEqual(phase.period.iso, "P3M")
        XCTAssertEqual(phase.cycles, 1)
        XCTAssertEqual(phase.recurrence, .once)
    }

    func testAccountTokenIsAUuidAndComesBackLowercase() throws {
        XCTAssertNil(try SubscriptionsCatalog.accountToken(""))
        let token = try XCTUnwrap(SubscriptionsCatalog.accountToken("6F2C1B9E-3A4D-4E5F-8A7B-1C2D3E4F5A6B"))
        XCTAssertEqual(SubscriptionsCatalog.accountText(token), "6f2c1b9e-3a4d-4e5f-8a7b-1c2d3e4f5a6b")
        XCTAssertEqual(SubscriptionsCatalog.accountText(nil), "")
        XCTAssertThrowsError(try SubscriptionsCatalog.accountToken("user@example.com")) { error in
            XCTAssertEqual(String(describing: error), "The account token must be a UUID.")
        }
    }

    func testUpdatesBeforeTheFirstListenerAreKeptForIt() {
        let updates = TransactionUpdates()
        (1...6).forEach { updates.offer(Data([UInt8($0)])) }
        let id = updates.watch()

        let received = (1...4).map { _ in read(updates, id) }

        XCTAssertEqual(received.map { $0.1 }, [Data([3]), Data([4]), Data([5]), Data([6])])
        XCTAssertTrue(received.allSatisfy { $0.0 == .success })
    }

    func testStopClosesOnlyItsChannelAndCloseFailsLaterWatches() {
        let updates = TransactionUpdates()
        let first = updates.watch()
        let second = updates.watch()
        updates.offer(Data([7]))
        XCTAssertEqual(read(updates, first).1, Data([7]))
        XCTAssertEqual(read(updates, second).1, Data([7]))

        updates.stop(first)
        XCTAssertEqual(read(updates, first).0, .failure)
        updates.offer(Data([8]))
        XCTAssertEqual(read(updates, second).1, Data([8]))

        updates.close()
        XCTAssertEqual(read(updates, updates.watch()).0, .failure)
    }

    private func read(_ updates: TransactionUpdates, _ id: Int) -> (ModuleResultStatus, Data) {
        var result: (ModuleResultStatus, Data)?
        updates.next(id) { status, payload in result = (status, payload) }
        return result ?? (.failure, Data("pending".utf8))
    }
}

/// What the StoreKit adapter builds for the two recorded products.
enum SubscriptionsCatalogFixture {
    static func rows() -> [[String: Any]] {
        let brl = "BRL"
        let year = CatalogPeriod(unit: .year, value: 1)
        let month = CatalogPeriod(unit: .month, value: 1)
        let upFront = CatalogOffer(
            billingPlan: SubscriptionsCatalog.upFront,
            phases: [
                .introductory(.freeTrial, formattedPrice: "R$ 0,00", price: 0, currency: brl, period: CatalogPeriod(unit: .week, value: 1), periodCount: 1),
                .regular(formattedPrice: "R$ 199,90", price: Decimal(string: "199.90")!, currency: brl, period: year),
            ],
            commitment: CatalogCommitment(formattedPrice: "R$ 199,90", price: Decimal(string: "199.90")!, currency: brl, period: year)
        )
        let monthly = CatalogOffer(
            billingPlan: SubscriptionsCatalog.monthly,
            phases: [.regular(formattedPrice: "R$ 19,90", price: Decimal(string: "19.90")!, currency: brl, period: month)],
            commitment: CatalogCommitment(formattedPrice: "R$ 238,80", price: Decimal(string: "238.80")!, currency: brl, period: year)
        )
        let legacy = CatalogOffer(
            billingPlan: nil,
            phases: [
                .introductory(.payAsYouGo, formattedPrice: "R$ 9,90", price: Decimal(string: "9.90")!, currency: brl, period: month, periodCount: 3),
                .regular(formattedPrice: "R$ 24,90", price: Decimal(string: "24.90")!, currency: brl, period: month),
            ],
            commitment: nil
        )
        return [
            SubscriptionsCatalog.row(id: "pro.yearly", title: "Pro yearly", description: "Every feature", price: "R$ 199,90", offers: [upFront, monthly]),
            SubscriptionsCatalog.row(id: "pro.monthly", title: "Pro monthly", description: "Every feature", price: "R$ 24,90", offers: [legacy]),
        ]
    }
}
