package com.eolentislabs.eolent.payments.api

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Refunds and reversals over HTTP (PRD P2, P3, X1). */
class RefundReversalTest : PaymentsTest() {
    private fun paid(
        amount: Any = 100,
        method: String = "cash",
    ): Answer {
        val seller = f.seller().id()
        return f
            .record(
                mapOf(
                    "sellerId" to seller,
                    "method" to method,
                    "paidAt" to f.now(),
                    "amount" to amount,
                    "currency" to "CZK",
                    "channel" to "inPerson",
                ),
            ).also { assertEquals(201, it.status, "${it.body}") }
    }

    private fun refund(
        payment: Answer,
        amount: Any,
        method: String = "bankTransfer",
    ) = f.refund(payment.id(), mapOf("method" to method, "paidAt" to f.now(), "amount" to amount))

    @Test
    @Trait("requirement", "P3")
    fun `a refund has its own method and channel, the payment's currency and invoice and a negative amount`() {
        val invoice = f.invoiceWithBalance(unitPrice = 100)
        val payment = f.pay(invoice, "121.00", method = "cash")
        assertEquals("inPerson", payment.body["channel"])
        val refund = refund(payment, "30.50")
        assertEquals(201, refund.status, "${refund.body}")
        assertEquals("refund", refund.body["kind"])
        assertEquals(payment.id(), refund.body["originalPaymentId"])
        assertEquals(invoice.id(), refund.body["invoiceId"])
        assertEquals(invoice.body["documentNumber"], refund.body["invoiceNumber"])
        assertEquals("bankTransfer", refund.body["method"], "a cash payment can be refunded by transfer")
        assertEquals("remote", refund.body["channel"], "the default of the new method")
        assertEquals(0, f.money(refund.body["amount"]).compareTo("-30.50".toBigDecimal()))
        assertEquals(0, f.money(refund.body["accountingAmount"]).compareTo("-30.50".toBigDecimal()))
        assertEquals("CZK", refund.body["currency"])
        val detail = admin.get("/api/v1/payments/${payment.id()}")
        assertEquals(listOf(refund.id()), (detail.body["refunds"] as List<*>).map { (it as Map<*, *>)["id"] })
    }

    @Test
    @Trait("requirement", "P3")
    fun `a refund gives back at most what the payment holds, counting the refunds not reversed`() {
        val payment = paid(100)
        val first = refund(payment, 60)
        assertEquals(201, first.status)
        val tooMuch = refund(payment, 41)
        assertEquals(400, tooMuch.status, "${tooMuch.body}")
        assertTrue("Payments.Payment.RefundExceedsPayment" in tooMuch.codes, "${tooMuch.body}")
        assertEquals(listOf("/amount"), tooMuch.pointers)
        assertEquals(201, refund(payment, 40).status, "exactly what is left")
        assertEquals(400, refund(payment, "0.01").status)
        // Reversing a refund gives its amount back to the payment.
        assertEquals(201, f.reverse(first.id()).status)
        assertEquals(201, refund(payment, 60).status)
        assertEquals(400, refund(payment, 1).status)
    }

    @Test
    @Trait("requirement", "P3")
    fun `only a payment that was not reversed is refunded`() {
        val payment = paid(100)
        val refund = refund(payment, 10)
        val ofRefund = refund(refund, 5)
        assertEquals(400, ofRefund.status)
        assertTrue("Payments.Payment.RefundOfNonPayment" in ofRefund.codes, "${ofRefund.body}")
        val reversal = f.reverse(refund.id())
        assertTrue("Payments.Payment.RefundOfNonPayment" in refund(reversal, 5).codes)
        val other = paid(80)
        assertEquals(201, f.reverse(other.id()).status)
        val ofReversed = refund(other, 5)
        assertTrue("Payments.Payment.PaymentReversed" in ofReversed.codes, "${ofReversed.body}")
        assertEquals(
            404,
            f
                .refund(
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                    mapOf("method" to "cash", "paidAt" to f.now(), "amount" to 1),
                ).status,
        )
        val bad = f.refund(payment.id(), mapOf("method" to "gold", "amount" to -1))
        assertEquals(400, bad.status)
        assertEquals(setOf("/method", "/paidAt", "/amount"), bad.pointers.toSet())
    }

    @Test
    @Trait("requirement", "P2")
    fun `a reversal takes the original's method, channel, location and register and has its own paidAt`() {
        val seller = f.seller().id()
        val payment =
            f.record(
                mapOf(
                    "sellerId" to seller,
                    "method" to "card",
                    "channel" to "inPerson",
                    "paidAt" to "2026-12-01T10:00:00Z",
                    "amount" to 70,
                    "currency" to "CZK",
                    "locationCode" to "SHOP-3",
                    "registerCode" to "R9",
                    "receiptNumber" to "0007",
                ),
            )
        val reversal = f.reverse(payment.id(), mapOf("paidAt" to "2026-12-02T08:00:00Z", "note" to "typed twice"))
        assertEquals(201, reversal.status, "${reversal.body}")
        assertEquals("reversal", reversal.body["kind"])
        assertEquals(payment.id(), reversal.body["originalPaymentId"])
        assertEquals("card", reversal.body["method"])
        assertEquals("inPerson", reversal.body["channel"])
        assertEquals("SHOP-3", reversal.body["locationCode"])
        assertEquals("R9", reversal.body["registerCode"])
        assertNull(reversal.body["receiptNumber"], "the receipt of the original is not the receipt of the correction")
        assertEquals("2026-12-02T08:00:00Z", reversal.body["paidAt"])
        assertEquals(0, f.money(reversal.body["amount"]).compareTo("-70".toBigDecimal()))
        val detail = admin.get("/api/v1/payments/${payment.id()}")
        assertEquals(reversal.id(), (detail.body["reversal"] as Map<*, *>)["id"])
        assertEquals(400, f.reverse(payment.id(), emptyMap()).status, "paidAt is required")
    }

    @Test
    @Trait("requirement", "P2")
    fun `a record is reversed at most once, a reversal is not reversed and a payment with live refunds waits`() {
        val payment = paid(100)
        val refund = refund(payment, 25)
        val blocked = f.reverse(payment.id())
        assertEquals(400, blocked.status)
        assertTrue("Payments.Payment.HasRefunds" in blocked.codes, "${blocked.body}")

        val refundReversal = f.reverse(refund.id())
        assertEquals(201, refundReversal.status, "a refund can be reversed")
        val again = f.reverse(refund.id())
        assertTrue("Payments.Payment.AlreadyReversed" in again.codes, "${again.body}")
        val ofReversal = f.reverse(refundReversal.id())
        assertTrue("Payments.Payment.ReversalOfReversal" in ofReversal.codes, "${ofReversal.body}")

        val done = f.reverse(payment.id())
        assertEquals(201, done.status, "the refund is reversed, so the payment can be: ${done.body}")
        assertEquals(0, f.money(done.body["amount"]).compareTo("-100".toBigDecimal()))
        assertEquals(
            404,
            f
                .reverse(
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                ).status,
        )
    }

    @Test
    @Trait("requirement", "P2")
    fun `a record is never changed or deleted`() {
        val payment = paid(100)
        for (method in listOf("PUT", "PATCH", "DELETE")) {
            val answer = admin.call(method, "/api/v1/payments/${payment.id()}", mapOf("amount" to 1))
            assertTrue(answer.status in setOf(404, 405, 415), "$method answers ${answer.status}")
        }
        assertEquals(0, f.money(admin.get("/api/v1/payments/${payment.id()}").body["amount"]).compareTo(100.toBigDecimal()))
    }

    @Test
    @Trait("requirement", "X1")
    fun `two refunds made at the same time cannot give back more than was paid`() {
        repeat(3) {
            val payment = paid(100)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val results = (1..2).map { pool.submit<Answer> { refund(payment, 60) } }.map { it.get(60, TimeUnit.SECONDS) }
                val statuses = results.map { it.status }.sorted()
                assertEquals(listOf(201, 400), statuses, "one wins, the other sees what the first took: ${results.map { it.body }}")
            } finally {
                pool.shutdownNow()
            }
            val given =
                jdbc.queryForObject(
                    "select coalesce(sum(amount), 0) from payments_payment where kind = 'refund' and original_payment_id = ?",
                    java.math.BigDecimal::class.java,
                    PaymentsDatabase.bind(java.util.UUID.fromString(payment.id())),
                )
            assertNotNull(given)
            assertEquals(0, given.compareTo("-60".toBigDecimal()))
        }
    }

    @Test
    @Trait("requirement", "X1")
    fun `two reversals of one record at the same time make one`() {
        val payment = paid(100)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val statuses =
                (1..2)
                    .map {
                        pool.submit<Answer> {
                            f.reverse(
                                payment.id(),
                            )
                        }
                    }.map { it.get(60, TimeUnit.SECONDS).status }
                    .sorted()
            assertEquals(listOf(201, 400), statuses)
        } finally {
            pool.shutdownNow()
        }
    }
}
