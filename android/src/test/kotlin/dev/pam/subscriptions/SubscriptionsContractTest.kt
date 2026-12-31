package dev.pam.subscriptions

import dev.pam.nativeapp.modules.ModuleCompletion
import dev.pam.nativeapp.modules.ModuleResultStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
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

        val expected = Json(fixture("android-products.json").readText()).value()
        assertEquals(plain(expected), plain(rows))
    }

    @Test
    fun aProductWithoutOffersKeepsItsLegacyRow() {
        val rows = SubscriptionsContract.productRows(listOf(ProductRow("pro", "Pro", "All", emptyList())))

        assertEquals(listOf(mapOf("id" to "pro", "title" to "Pro", "description" to "All", "price" to "", "offerToken" to "", "offers" to emptyList<Any>())), rows)
    }

    @Test
    fun theAccountTokenIsALowercaseUuidOrNothing() {
        assertNull(SubscriptionsContract.obfuscatedAccountId(""))
        assertEquals(
            "6f2c1b9e-3a4d-4e5f-8a7b-1c2d3e4f5a6b",
            SubscriptionsContract.obfuscatedAccountId("6F2C1B9E-3A4D-4E5F-8A7B-1C2D3E4F5A6B"),
        )
        listOf("user@example.com", "6f2c1b9e3a4d4e5f8a7b1c2d3e4f5a6b", "6f2c1b9e-3a4d-4e5f-8a7b-1c2d3e4f5a6b\n").forEach {
            assertThrows(IllegalArgumentException::class.java) { SubscriptionsContract.obfuscatedAccountId(it) }
        }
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

    @Test
    fun purchaseBuysTheRequestedOfferOrTheOnlyOne() {
        val base = OfferChoice("token-monthly", "monthly", "")
        val trial = OfferChoice("token-monthly-trial", "monthly", "trial-7d")
        val annual = OfferChoice("token-annual", "annual", "")

        assertEquals("token-monthly-trial", chooseOffer(listOf(base, trial, annual), "token-monthly-trial"))
        assertEquals("token-monthly", chooseOffer(listOf(base), ""))
        assertEquals(
            "Subscription offer not found.",
            assertThrows(IllegalArgumentException::class.java) { chooseOffer(listOf(base), "token-gone") }.message,
        )
        assertThrows(IllegalArgumentException::class.java) { chooseOffer(emptyList(), "") }
        val ambiguous = assertThrows(IllegalArgumentException::class.java) { chooseOffer(listOf(base, trial, annual), "") }
        assertEquals(
            "This subscription has 3 offers (monthly, monthly/trial-7d, annual): pass the offerToken of the one to buy, from products().",
            ambiguous.message,
        )
    }

    @Test
    fun aSecondPurchaseDoesNotTakeOverTheRunningOne() {
        val flow = PurchaseFlow<String>()
        val first = flow.begin("pro", "first callback")!!

        assertNull(flow.begin("pro.yearly", "second callback"))
        assertNull(flow.launched())
        first.launched = true
        assertEquals("first callback", flow.launched()?.completion)
        assertTrue(flow.end(first))
        assertTrue(!flow.end(first))

        val next = flow.begin("pro.yearly", "second callback")!!
        assertEquals("pro.yearly", next.productId)
        flow.clear()
        assertNull(flow.launched())
        assertTrue(!flow.end(next))
    }

    @Test
    fun aStepThatThrowsEndsThePurchaseSoTheNextOneStarts() {
        val flow = PurchaseFlow<String>()
        val failures = mutableListOf<Pair<String, String>>()
        val fail = { completion: String, message: String -> failures += completion to message }
        val first = flow.begin("pro", "first callback")!!

        flow.guard(first, fail) {
            first.launched = true
            throw IllegalStateException("launchBillingFlow failed")
        }

        assertEquals(listOf("first callback" to "launchBillingFlow failed"), failures)
        assertNull(flow.launched())
        val second = flow.begin("pro", "second callback")
        assertEquals("second callback", second?.completion)

        flow.guard(second!!, fail) { throw IllegalArgumentException() }
        assertEquals("second callback" to IllegalArgumentException::class.java.name, failures.last())
    }

    @Test
    fun anExceptionAfterThePurchaseEndedIsRethrownNotReportedTwice() {
        val flow = PurchaseFlow<String>()
        val failures = mutableListOf<String>()
        val entry = flow.begin("pro", "callback")!!

        val thrown = assertThrows(IllegalStateException::class.java) {
            flow.guard(entry, { _, message -> failures += message }) {
                assertTrue(flow.end(entry))
                throw IllegalStateException("after the answer")
            }
        }

        assertEquals("after the answer", thrown.message)
        assertEquals(emptyList<String>(), failures)
        assertTrue(flow.begin("pro", "next") != null)
    }

    @Test
    fun onlyThePurchasedProductAnswersThePurchaseTheRestAreUpdates() {
        val pendingDone = "pending-basic" to listOf("basic")
        val bought = "bought-pro" to listOf("pro")
        val again = "bought-pro-again" to listOf("pro")
        val products = { purchase: Pair<String, List<String>> -> purchase.second }

        assertEquals(Routing(bought, listOf(pendingDone, again)), route("pro", listOf(pendingDone, bought, again), products))
        assertEquals(Routing(null, listOf(pendingDone)), route("pro", listOf(pendingDone), products))
        assertEquals(Routing(null, listOf(pendingDone, bought)), route(null, listOf(pendingDone, bought), products))
        assertEquals(Routing<Pair<String, List<String>>>(null, emptyList()), route("pro", emptyList(), products))
    }

    /** Numbers as Long, so Int and Long fields compare with the parsed fixture. */
    private fun plain(value: Any?): Any? = when (value) {
        is List<*> -> value.map(::plain)
        is Map<*, *> -> value.mapValues { plain(it.value) }
        is Number -> value.toLong()
        else -> value
    }

    /** The fixture from the plugin root, whether Gradle runs in android/ or in a generated harness. */
    private fun fixture(name: String): File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "tests/fixtures/$name") }
            .firstOrNull(File::isFile)
            ?: error("tests/fixtures/$name not found above ${File("").absolutePath}")

    /** Minimal JSON reader for the fixtures: the plugin harness gives tests only JUnit and android.jar stubs. */
    private class Json(private val text: String) {
        private var at = 0

        fun value(): Any? {
            skip()
            return when (text[at]) {
                '{' -> obj()
                '[' -> array()
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> number()
            }
        }

        private fun obj(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            at++
            skip()
            if (text[at] == '}') return map.also { at++ }
            while (true) {
                skip()
                val key = string()
                skip()
                check(text[at++] == ':')
                map[key] = value()
                skip()
                if (text[at++] == '}') return map
            }
        }

        private fun array(): List<Any?> {
            val list = ArrayList<Any?>()
            at++
            skip()
            if (text[at] == ']') return list.also { at++ }
            while (true) {
                list.add(value())
                skip()
                if (text[at++] == ']') return list
            }
        }

        private fun string(): String {
            check(text[at++] == '"')
            val out = StringBuilder()
            while (text[at] != '"') {
                val c = text[at++]
                if (c != '\\') {
                    out.append(c)
                    continue
                }
                when (val e = text[at++]) {
                    'u' -> out.append(text.substring(at, at + 4).toInt(16).toChar()).also { at += 4 }
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    else -> out.append(e)
                }
            }
            at++
            return out.toString()
        }

        private fun number(): Long {
            val start = at
            while (at < text.length && (text[at] == '-' || text[at].isDigit())) at++
            return text.substring(start, at).toLong()
        }

        private fun literal(word: String, value: Any?): Any? {
            check(text.startsWith(word, at))
            at += word.length
            return value
        }

        private fun skip() {
            while (at < text.length && text[at].isWhitespace()) at++
        }
    }

    private fun read(updates: TransactionUpdates, id: Int): Pair<ModuleResultStatus, ByteArray> {
        var result: Pair<ModuleResultStatus, ByteArray>? = null
        updates.next(id, ModuleCompletion { status, payload -> result = status to payload })
        return checkNotNull(result) { "the read did not complete synchronously" }
    }
}
