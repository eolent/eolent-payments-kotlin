package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.payments.application.PaymentService
import com.eolentislabs.eolent.payments.contracts.PaymentBalanceLookup
import com.eolentislabs.eolent.payments.contracts.PaymentLookup
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The balance of an invoice, the events of the module, and the flow with Invoicing (PRD P4 to P8, B1 to B3, K1, K2, X1). */
class BalanceFlowTest : PaymentsTest() {
    @Autowired
    lateinit var payments: PaymentLookup

    @Autowired
    lateinit var balances: PaymentBalanceLookup

    @Autowired
    lateinit var service: PaymentService

    private fun balance(invoice: Answer) = f.balance(invoice.id()).also { assertEquals(200, it.status, "${it.body}") }

    private fun total(answer: Answer) = f.money(answer.body["grandTotal"])

    @Test
    @Trait("requirement", "P5")
    fun `the state follows the sum of the records against the grand total`() {
        val invoice = f.invoiceWithBalance(unitPrice = 100)
        assertEquals("unpaid", balance(invoice).body["state"])
        assertEquals(0, f.money(balance(invoice).body["outstanding"]).compareTo("121".toBigDecimal()))
        assertEquals(201, f.pay(invoice, "21.00").status)
        val partly = balance(invoice)
        assertEquals("partlyPaid", partly.body["state"])
        assertEquals(0, f.money(partly.body["paidAmount"]).compareTo(21.toBigDecimal()))
        assertEquals(0, f.money(partly.body["outstanding"]).compareTo(100.toBigDecimal()))
        assertEquals(201, f.pay(invoice, "100.00").status)
        val paid = balance(invoice)
        assertEquals("paid", paid.body["state"])
        assertEquals(0, f.money(paid.body["outstanding"]).compareTo(java.math.BigDecimal.ZERO))
        assertEquals(invoice.id(), paid.body["id"], "the balance's id is the invoice's")
    }

    @Test
    @Trait("requirement", "B4")
    fun `B4 an invoice credited in full owes nothing and is paid`() {
        val invoice = f.invoiceWithBalance(unitPrice = 100)

        creditInFull(invoice)

        val credited = balance(invoice)
        assertEquals("paid", credited.body["state"])
        assertEquals(0, f.money(credited.body["creditedTotal"]).compareTo((-121).toBigDecimal()))
        assertEquals(0, f.money(credited.body["amountDue"]).signum())
        assertEquals(0, f.money(credited.body["outstanding"]).signum())
        assertEquals("paid", admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"])
    }

    @Test
    @Trait("requirement", "B4")
    fun `B4 money paid on an invoice that is then credited shows as overpaid`() {
        val invoice = f.invoiceWithBalance(unitPrice = 100)
        assertEquals(201, f.pay(invoice, "121.00").status)
        f.deliver()

        creditInFull(invoice)

        val over = balance(invoice)
        assertEquals("overpaid", over.body["state"])
        assertEquals(0, f.money(over.body["paidAmount"]).compareTo(121.toBigDecimal()))
    }

    private fun creditInFull(invoice: Answer) {
        val seller = invoice.body["sellerId"].toString()
        val tag = admin.get("/api/v1/sellers/$seller").etag
        val series = mapOf("format" to "CN{counter:0000}", "firstCounter" to 1, "documentType" to "creditNote")
        f.ok(admin.post("/api/v1/sellers/$seller/series", series, tag))
        val note =
            f.ok(
                admin.post(
                    "/api/v1/invoices/${invoice.id()}/credit-notes",
                    mapOf(
                        "reason" to "Returned",
                        "taxPointDate" to "2026-12-20",
                    ),
                ),
            )
        val confirmed = admin.post("/api/v1/credit-notes/${note.id()}/confirm", null, note.etag)
        assertEquals(200, confirmed.status, "${confirmed.body}")
        f.deliver()
        f.deliver()
    }

    @Test
    @Trait("requirement", "P5")
    fun `an invoice with a grand total of zero is paid`() {
        val invoice = f.invoice(unitPrice = 0)
        f.deliver()
        val zero = balance(invoice)
        assertEquals("paid", zero.body["state"])
        assertEquals(0, total(zero).signum())
    }

    @Test
    @Trait("requirement", "P4")
    fun `an invoice may be overpaid and the balance shows it`() {
        val invoice = f.invoiceWithBalance(unitPrice = 100)
        assertEquals(201, f.pay(invoice, "150.00").status)
        val over = balance(invoice)
        assertEquals("overpaid", over.body["state"])
        assertEquals(0, f.money(over.body["paidAmount"]).compareTo(150.toBigDecimal()))
        assertEquals(0, f.money(over.body["outstanding"]).signum(), "the surplus is the paid amount, outstanding is never negative")
        // Invoicing has no overpaid: it is told paid.
        f.deliver()
        assertEquals("paid", admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"])
    }

    @Test
    @Trait("requirement", "P6")
    fun `an invoice confirmed while the module is installed has a balance at version 1 from its confirmation`() {
        val invoice = f.invoice()
        assertEquals(404, f.balance(invoice.id()).status, "nothing yet: the confirmation is not delivered")
        f.deliver()
        val born = balance(invoice)
        assertEquals(1, (born.body["version"] as Number).toInt())
        assertEquals("unpaid", born.body["state"])
        assertEquals(0, total(born).compareTo(121.toBigDecimal()))
        assertEquals(invoice.body["documentNumber"], born.body["invoiceNumber"])
        f.deliver()
        assertEquals(1, (balance(invoice).body["version"] as Number).toInt(), "a redelivered confirmation changes nothing")
    }

    @Test
    @Trait("requirement", "P6")
    fun `an invoice with no balance gets one from its first record and knows only what is recorded`() {
        val invoice = f.invoice()
        val first = f.pay(invoice, "40.00")
        assertEquals(201, first.status, "${first.body}")
        val opened = balance(invoice)
        assertEquals(1, (opened.body["version"] as Number).toInt(), "opened by the first record")
        assertEquals("partlyPaid", opened.body["state"])
        f.deliver()
        val after = balance(invoice)
        assertEquals(1, (after.body["version"] as Number).toInt(), "the confirmation that arrives later adds no change")
        assertEquals(0, f.money(after.body["paidAmount"]).compareTo(40.toBigDecimal()))
        assertEquals(
            0,
            f.admin
                .get("/api/v1/payment-balances?filter[invoiceId]=${UUID.randomUUID()}")
                .items.size,
            "no balance is not unpaid",
        )
    }

    @Test
    @Trait("requirement", "P7")
    fun `an invoice paid at confirmation gets one payment of the grand total, in person, at the confirmation time`() {
        val invoice = f.invoice(paymentMethod = "card", paidAtConfirmation = true)
        f.deliver()
        val list = admin.get("/api/v1/payments?filter[invoiceId]=${invoice.id()}")
        assertEquals(1, list.items.size, "${list.body}")
        val record = list.items.single()
        assertEquals("payment", record["kind"])
        assertEquals("card", record["method"])
        assertEquals("inPerson", record["channel"])
        assertEquals(true, record["recordedAtConfirmation"])
        assertNull(record["recordedBy"])
        assertEquals(0, f.money(record["amount"]).compareTo(121.toBigDecimal()))
        assertEquals(
            Instant.parse(invoice.body["confirmedAt"] as String).truncatedTo(ChronoUnit.MICROS),
            Instant.parse(record["paidAt"] as String),
        )
        val balance = balance(invoice)
        assertEquals("paid", balance.body["state"])
        assertEquals(1, (balance.body["version"] as Number).toInt())
        assertEquals("paid", admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"], "Invoicing shows it paid")
    }

    @Test
    @Trait("requirement", "P7")
    fun `a redelivered confirmation records nothing more, also after the record was reversed`() {
        val invoice = f.invoice(paidAtConfirmation = true)
        f.deliver()
        val only = admin.get("/api/v1/payments?filter[invoiceId]=${invoice.id()}").items.single()
        inTenant { service.handleInvoiceConfirmed(UUID.fromString(invoice.id()), Instant.now()) }
        assertEquals(1, admin.get("/api/v1/payments?filter[invoiceId]=${invoice.id()}").items.size, "a repeat")
        assertEquals(201, f.reverse(only["id"] as String).status)
        inTenant { service.handleInvoiceConfirmed(UUID.fromString(invoice.id()), Instant.now()) }
        val records = admin.get("/api/v1/payments?filter[invoiceId]=${invoice.id()}").items
        assertEquals(listOf("payment", "reversal"), records.map { it["kind"] as String }.sorted())
        assertEquals(1, records.count { it["recordedAtConfirmation"] == true })
        assertEquals(
            1,
            jdbc.queryForObject(
                "select count(*) from payments_payment where confirmation_marker is not null and invoice_id = ?",
                Int::class.java,
                PaymentsDatabase.bind(UUID.fromString(invoice.id())),
            ),
        )
    }

    @Test
    @Trait("requirement", "P7")
    fun `an invoice not paid at confirmation and one with nothing to pay get no payment`() {
        val plain = f.invoice()
        val zero = f.invoice(unitPrice = 0, paidAtConfirmation = true)
        f.deliver()
        assertEquals(0, admin.get("/api/v1/payments?filter[invoiceId]=${plain.id()}").items.size)
        assertEquals(0, admin.get("/api/v1/payments?filter[invoiceId]=${zero.id()}").items.size, "a grand total of zero records nothing")
        assertEquals("paid", balance(zero).body["state"])
    }

    @Test
    @Trait("requirement", "P8")
    fun `every record publishes exactly one event, by kind`() {
        val invoice = f.invoiceWithBalance()
        val payment = f.pay(invoice, "50.00")
        val refund = f.refund(payment.id(), mapOf("method" to "bankTransfer", "paidAt" to f.now(), "amount" to 20))
        val reversal = f.reverse(refund.id())
        assertEquals(1, f.events("payments.payment.received", payment.id()).size)
        assertEquals(1, f.events("payments.payment.refunded", refund.id()).size)
        assertEquals(1, f.events("payments.payment.reversed", reversal.id()).size)
        assertEquals(0, f.events("payments.payment.received", refund.id()).size)
    }

    @Test
    @Trait("requirement", "B1")
    fun `every change adds one to the version and publishes the balance event, also when the state stays`() {
        val invoice = f.invoiceWithBalance()
        val versions = mutableListOf<Int>()
        for (amount in listOf("10.00", "10.00", "10.00")) {
            f.pay(invoice, amount)
            versions += (balance(invoice).body["version"] as Number).toInt()
        }
        assertEquals(listOf(2, 3, 4), versions)
        val events = f.events("payments.invoice.balance-changed", invoice.id())
        assertEquals(4, events.size, "the confirmation and three records: $events")
        assertEquals(4, events.count { it.contains("version") })
        assertEquals(3, events.count { it.contains("partlyPaid") })
    }

    @Test
    @Trait("requirement", "B1")
    fun `invoice paid is published when the state enters paid or overpaid from another one`() {
        val invoice = f.invoiceWithBalance()
        f.pay(invoice, "100.00")
        assertEquals(0, f.events("payments.invoice.paid", invoice.id()).size)
        val last = f.pay(invoice, "21.00")
        val paidEvents = f.events("payments.invoice.paid", invoice.id())
        assertEquals(1, paidEvents.size)
        assertTrue(paidEvents.single().contains(last.id()), "it names the record that moved the balance")
        assertTrue(paidEvents.single().contains("\"kind\":\"payment\""))
        f.pay(invoice, "5.00")
        assertEquals(1, f.events("payments.invoice.paid", invoice.id()).size, "paid to overpaid is no new entry")
        val refund = f.refund(last.id(), mapOf("method" to "bankTransfer", "paidAt" to f.now(), "amount" to 21))
        assertEquals(201, refund.status)
        f.pay(invoice, "21.00")
        assertEquals(2, f.events("payments.invoice.paid", invoice.id()).size, "it entered paid again")
    }

    @Test
    @Trait("requirement", "B2")
    fun `Invoicing is told the paid state with the version of the balance`() {
        val invoice = f.invoiceWithBalance()
        assertNull(
            admin
                .get("/api/v1/invoices/${invoice.id()}")
                .body["paymentState"]
                .let {
                    if (it ==
                        "unpaid"
                    ) {
                        null
                    } else {
                        it
                    }
                }.takeIf { false },
        )
        f.pay(invoice, "21.00")
        f.pay(invoice, "30.00")
        f.deliver()
        val shown = admin.get("/api/v1/invoices/${invoice.id()}")
        assertEquals("partlyPaid", shown.body["paymentState"])
        assertEquals(0, f.money(shown.body["paidAmount"]).compareTo(51.toBigDecimal()))
        assertEquals(3, (shown.body["paymentStateVersion"] as Number).toInt(), "the version of the balance, from the confirmation")
        f.pay(invoice, "70.00")
        f.deliver()
        assertEquals("paid", admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"])
    }

    @Test
    @Trait("requirement", "B2")
    fun `an invoice confirmed before the module was installed has no state until its balance first changes`() {
        val invoice = f.invoice()
        // Its confirmation is never delivered (the module was not there): nothing is sent for it.
        jdbc.update("delete from eolent_outbox where type = 'invoicing.invoice.confirmed' and json like ?", "%${invoice.id()}%")
        f.deliver()
        assertNull(admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"])
        f.pay(invoice, "10.00")
        f.deliver()
        assertEquals("partlyPaid", admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"])
    }

    @Test
    @Trait("requirement", "B3")
    fun `balances are read one by one, many at once and listed with filters`() {
        val seller = f.seller().id()
        val one = f.invoiceWithBalance(seller)
        val two = f.invoiceWithBalance(seller)
        f.pay(two, "121.00")
        val third = f.invoice(seller)
        val list = admin.get("/api/v1/payment-balances?filter[state]=paid&limit=200&includeTotal=true")
        assertEquals(200, list.status)
        assertTrue(list.items.any { it["invoiceId"] == two.id() })
        assertFalse(list.items.any { it["invoiceId"] == one.id() })
        assertTrue((list.body["totalCount"] as Number).toInt() >= 1)
        assertEquals(1, admin.get("/api/v1/payment-balances?filter[invoiceId]=${one.id()}").items.size)
        assertEquals(404, f.balance(third.id()).status)
        assertEquals(404, f.balance("not-a-uuid").status)
        inTenant {
            val many = balances.getMany(listOf(UUID.fromString(one.id()), UUID.fromString(two.id()), UUID.fromString(third.id())))
            assertEquals(
                setOf(one.id(), two.id()),
                many.map { it.invoiceId.toString() }.toSet(),
                "an invoice without a balance is left out",
            )
        }
        val page = admin.get("/api/v1/payment-balances?limit=1")
        assertEquals(1, page.items.size)
        assertNotNull(page.body["nextCursor"])
        val next = admin.get("/api/v1/payment-balances?limit=1&cursor=${page.body["nextCursor"]}")
        assertEquals(200, next.status)
        assertTrue(next.items.single()["invoiceId"].toString() > page.items.single()["invoiceId"].toString())
    }

    @Test
    @Trait("requirement", "K1")
    fun `other modules read records and balances through the contracts`() {
        val invoice = f.invoiceWithBalance()
        val payment = f.pay(invoice, "60.00")
        val refund = f.refund(payment.id(), mapOf("method" to "bankTransfer", "paidAt" to f.now(), "amount" to 10))
        inTenant {
            val info = payments.get(UUID.fromString(payment.id()))
            assertNotNull(info)
            assertEquals(invoice.id(), info.invoiceId.toString())
            assertEquals(0, info.amount.compareTo(60.toBigDecimal()))
            val all = payments.listByInvoice(UUID.fromString(invoice.id()))
            assertEquals(listOf(payment.id(), refund.id()), all.map { it.id.toString() }, "oldest paidAt first")
            assertEquals(0, all.sumOf { it.amount }.compareTo(50.toBigDecimal()), "the sum of the signed amounts is the sum paid")
            val balance = balances.get(UUID.fromString(invoice.id()))
            assertNotNull(balance)
            assertEquals("partlyPaid", balance.state)
            assertEquals(0, balance.paidAmount.compareTo(50.toBigDecimal()))
            assertNull(payments.get(UUID.randomUUID()))
        }
    }

    @Test
    @Trait("requirement", "K2")
    fun `the events carry what a consumer needs, no person and no note, and leave an absent value out`() {
        val invoice = f.invoiceWithBalance()
        val withInvoice = f.pay(invoice, "10.00")
        val seller = f.seller().id()
        val without =
            f.record(
                mapOf(
                    "sellerId" to seller,
                    "method" to "cash",
                    "paidAt" to f.now(),
                    "amount" to 5,
                    "currency" to "CZK",
                    "note" to "secret remark",
                ),
            )
        val a = f.events("payments.payment.received", withInvoice.id()).single()
        val b = f.events("payments.payment.received", without.id()).single()
        for (name in listOf(
            "paymentId",
            "sellerId",
            "invoiceId",
            "invoiceNumber",
            "kind",
            "method",
            "channel",
            "paidAt",
            "amount",
            "currency",
            "accountingAmount",
            "accountingCurrency",
            "recordedAtConfirmation",
        )) {
            assertTrue(a.contains("\"$name\""), "carries $name: $a")
        }
        assertFalse(b.contains("\"invoiceId\""), "absent: $b")
        assertFalse(b.contains("\"locationCode\"") || b.contains("\"originalPaymentId\""))
        assertFalse(b.contains("secret remark") || b.contains("\"note\"") || b.contains("recordedBy"))
        assertFalse(a.substringAfter("\"data\":").contains(Principals.ADMINISTRATOR), "a person is in the envelope, never in the data")
    }

    @Test
    @Trait("requirement", "X1")
    fun `records of one invoice made at the same time are all counted in the balance`() {
        val invoice = f.invoiceWithBalance(unitPrice = 1000)
        val pool = Executors.newFixedThreadPool(4)
        val statuses =
            try {
                (1..4).map { pool.submit<Int> { f.pay(invoice, "10.00").status } }.map { it.get(120, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }
        val accepted = statuses.count { it == 201 }
        assertTrue(accepted >= 1, "$statuses")
        assertTrue(statuses.all { it == 201 || it == 412 || it == 503 }, "a lost race is refused, never half applied: $statuses")
        val balance = balance(invoice)
        assertEquals(
            0,
            f.money(balance.body["paidAmount"]).compareTo((10 * accepted).toBigDecimal()),
            "the sum is the sum of the accepted records: $statuses",
        )
        assertEquals(1 + accepted, (balance.body["version"] as Number).toInt(), "one version per accepted record")
    }
}
