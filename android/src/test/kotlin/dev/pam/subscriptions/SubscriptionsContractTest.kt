package dev.pam.subscriptions

import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionsContractTest {
    /** The rows PHP decodes in tests/run.php, from the same recorded Play payload. */
    @Test
    fun productRowsMatchTheRecordedPlayPayload() {
        val installments = OfferRow(
            offerToken = "token-annual-installments",
            basePlanId = "annual-installments",
            offerId = "",
            tags = emptyList(),
            phases = listOf(PhaseRow("R$ 19,90", 19_900_000, "BRL", "P1M", 0, 1)),
            installment = InstallmentRow(12, 12),
        )
        val trial = OfferRow(
            offerToken = "token-monthly-trial",
            basePlanId = "monthly",
            offerId = "trial-7d",
            tags = listOf("trial"),
            phases = listOf(
                PhaseRow("Free", 0, "BRL", "P1W", 1, 2),
                PhaseRow("R$ 24,90", 24_900_000, "BRL", "P1M", 0, 1),
            ),
            installment = null,
        )
        val rows = SubscriptionsContract.productRows(
            listOf(ProductRow("pro", "Pro (Example)", "Every feature", listOf(installments, trial))),
        )

        val expected = JSONArray(File("../tests/fixtures/android-products.json").readText())
        assertEquals(plain(expected), plain(rows))
    }

    @Test
    fun aProductWithoutOffersKeepsItsLegacyRow() {
        val rows = SubscriptionsContract.productRows(listOf(ProductRow("pro", "Pro", "All", emptyList())))

        assertEquals(1, rows.length())
        val row = rows.getJSONObject(0)
        assertEquals("", row.getString("price"))
        assertEquals("", row.getString("offerToken"))
        assertEquals(0, row.getJSONArray("offers").length())
    }

    @Test
    fun updatesBeforeTheFirstListenerAreKeptForIt() {
        val updates = TransactionUpdates()
        (1..6).forEach { updates.offer(byteArrayOf(it.toByte())) }

        val id = updates.watch()
        val received = (1..4).map { read(updates, id) }

        assertEquals(listOf(3, 4, 5, 6), received.map { it.second.single().toInt() })
        assertTrue(received.all { it.first == ModuleResultStatus.SUCCESS })
    }

    @Test
    fun everyListenerReceivesLiveUpdatesAndStopClosesOnlyItsChannel() {
        val updates = TransactionUpdates()
        val first = updates.watch()
        val second = updates.watch()

        updates.offer(byteArrayOf(7))
        assertEquals(7, read(updates, first).second.single().toInt())
        assertEquals(7, read(updates, second).second.single().toInt())

        updates.stop(first)
        assertEquals(ModuleResultStatus.FAILURE, read(updates, first).first)
        updates.offer(byteArrayOf(8))
        assertEquals(8, read(updates, second).second.single().toInt())
    }

    @Test
    fun closeFailsPendingReadsAndLaterWatches() {
        val updates = TransactionUpdates()
        val id = updates.watch()
        var pending: ModuleResultStatus? = null
        updates.next(id) { status, _ -> pending = status }

        updates.close()
        updates.offer(byteArrayOf(1))

        assertEquals(ModuleResultStatus.FAILURE, pending)
        assertEquals(ModuleResultStatus.FAILURE, read(updates, updates.watch()).first)
    }

    /** JSON as plain lists and maps, so the comparison ignores key order. */
    private fun plain(value: Any?): Any? = when (value) {
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
        is Number -> value.toLong()
        else -> value
    }

    private fun read(updates: TransactionUpdates, id: Int): Pair<ModuleResultStatus, ByteArray> {
        var result: Pair<ModuleResultStatus, ByteArray>? = null
        updates.next(id, ModuleCompletion { status, payload -> result = status to payload })
        return checkNotNull(result) { "the read did not complete synchronously" }
    }
}
