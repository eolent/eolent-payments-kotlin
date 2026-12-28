package com.eolentislabs.eolent.payments.api

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Recording a payment over HTTP (PRD R1 to R4, P1, H1, H2). */
class RecordingTest : PaymentsTest() {
    private fun cash(
        sellerId: String,
        extra: Map<String, Any?> = emptyMap(),
    ) = mapOf<String, Any?>(
        "sellerId" to sellerId,
        "method" to "cash",
        "paidAt" to f.now(),
        "amount" to 50,
        "currency" to "CZK",
    ) + extra

    @Test
    @Trait("requirement", "R1")
    fun `a payment without an invoice is recorded for an active seller`() {
        val seller = f.seller()
        val note = "  for the till  "
        val answer =
            f.record(
                cash(
                    seller.id(),
                    mapOf(
                        "locationCode" to "SHOP-1",
                        "registerCode" to "R2",
                        "receiptNumber" to "0042",
                        "note" to note,
                    ),
                ),
            )
        assertEquals(201, answer.status, "${answer.body}")
        assertEquals("/api/v1/payments/${answer.id()}", answer.location)
        assertEquals("payment", answer.body["kind"])
        assertEquals(seller.id(), answer.body["sellerId"])
        assertNull(answer.body["invoiceId"])
        assertEquals("inPerson", answer.body["channel"], "the default of cash")
        assertEquals(0, f.money(answer.body["amount"]).compareTo(50.toBigDecimal()))
        assertEquals(0, f.money(answer.body["accountingAmount"]).compareTo(50.toBigDecimal()), "the accounting currency of the seller")
        assertEquals("CZK", answer.body["accountingCurrency"])
        assertEquals("SHOP-1", answer.body["locationCode"])
        assertEquals("for the till", answer.body["note"], "a note is trimmed")
        assertEquals(false, answer.body["recordedAtConfirmation"])
        assertEquals(Principals.ADMINISTRATOR, answer.body["recordedBy"])
        assertEquals(answer.body["recordedAt"], answer.body["createdAt"])
        val read = admin.get("/api/v1/payments/${answer.id()}")
        assertEquals(200, read.status)
        assertEquals(emptyList<Any>(), read.body["refunds"])
        assertNull(read.body["reversal"])
    }

    @Test
    @Trait("requirement", "R1")
    fun `a payment without a seller that exists and is active is refused`() {
        val unknown =
            f.record(
                cash(
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                ),
            )
        assertEquals(400, unknown.status, "${unknown.body}")
        assertTrue("Payments.Payment.SellerNotFound" in unknown.codes, "${unknown.body}")
        assertEquals(listOf("/sellerId"), unknown.pointers)

        val seller = f.seller()
        val read = admin.get("/api/v1/sellers/${seller.id()}")
        f.ok(admin.post("/api/v1/sellers/${seller.id()}/deactivate", null, read.etag), 200)
        val inactive = f.record(cash(seller.id()))
        assertTrue("Payments.Payment.SellerNotActive" in inactive.codes, "${inactive.body}")
    }

    @Test
    @Trait("requirement", "R1")
    fun `an amount is positive with at most two decimals and the other fields are checked`() {
        val seller = f.seller().id()
        for (bad in listOf(0, -5, "12.345", 1_000_000_000_000)) {
            val answer = f.record(cash(seller, mapOf("amount" to bad)))
            assertEquals(400, answer.status, "$bad: ${answer.body}")
            assertEquals(listOf("/amount"), answer.pointers, "$bad")
        }
        assertEquals(201, f.record(cash(seller, mapOf("amount" to "12.30"))).status)
        val several =
            f.record(
                cash(seller, mapOf("method" to "gold", "currency" to "czk", "channel" to "somewhere", "locationCode" to "x".repeat(51))),
            )
        assertEquals(400, several.status)
        assertEquals(setOf("/method", "/currency", "/channel", "/locationCode"), several.pointers.toSet())
        val empty = f.record(emptyMap())
        assertEquals(400, empty.status)
        assertTrue(setOf("/sellerId", "/method", "/paidAt", "/amount", "/currency").all { it in empty.pointers }, "${empty.pointers}")
    }

    @Test
    @Trait("requirement", "R2")
    fun `paidAt has any offset, is returned in UTC and is never more than five minutes ahead`() {
        val seller = f.seller().id()
        val offset = OffsetDateTime.of(2026, 12, 1, 10, 30, 0, 0, ZoneOffset.ofHours(2)).toString()
        val past = f.record(cash(seller, mapOf("paidAt" to offset)))
        assertEquals(201, past.status, "${past.body}")
        assertEquals(Instant.parse("2026-12-01T08:30:00Z"), Instant.parse(past.body["paidAt"] as String), "UTC")
        assertTrue((past.body["paidAt"] as String).endsWith("Z"))

        val soon = Instant.now().plus(4, ChronoUnit.MINUTES).toString()
        assertEquals(201, f.record(cash(seller, mapOf("paidAt" to soon))).status, "a clock a little ahead is tolerated")
        val later = f.record(cash(seller, mapOf("paidAt" to Instant.now().plus(10, ChronoUnit.MINUTES).toString())))
        assertEquals(400, later.status)
        assertTrue("Payments.Payment.PaidAtInFuture" in later.codes, "${later.body}")
        assertEquals(listOf("/paidAt"), later.pointers)
    }

    @Test
    @Trait("requirement", "R3")
    fun `the accounting amount of a payment for an invoice is the amount times the rate rounded half away from zero`() {
        val invoice = f.invoiceWithBalance(currency = "EUR", conversionRate = 25, unitPrice = 100)
        assertEquals("EUR", invoice.body["currency"])
        val answer = f.pay(invoice, "10.01")
        assertEquals(201, answer.status, "${answer.body}")
        assertEquals(0, f.money(answer.body["accountingAmount"]).compareTo("250.25".toBigDecimal()))
        assertEquals("CZK", answer.body["accountingCurrency"])
        val half = f.pay(invoice, "0.01")
        assertEquals(0, f.money(half.body["accountingAmount"]).compareTo("0.25".toBigDecimal()))
    }

    @Test
    @Trait("requirement", "R3")
    fun `a payment without an invoice in a foreign currency states its accounting amount`() {
        val seller = f.seller().id()
        val missing = f.record(cash(seller, mapOf("currency" to "EUR")))
        assertEquals(400, missing.status)
        assertTrue("Payments.Payment.AccountingAmountRequired" in missing.codes, "${missing.body}")
        assertEquals(listOf("/accountingAmount"), missing.pointers)
        val stated = f.record(cash(seller, mapOf("currency" to "EUR", "accountingAmount" to "1260.50")))
        assertEquals(201, stated.status, "${stated.body}")
        assertEquals(0, f.money(stated.body["accountingAmount"]).compareTo("1260.50".toBigDecimal()))
        assertEquals("EUR", stated.body["currency"])
        assertEquals("CZK", stated.body["accountingCurrency"])
    }

    @Test
    @Trait("requirement", "R4")
    fun `recording, refunding and reversing need an Idempotency-Key and a repeat returns the first record`() {
        val seller = f.seller().id()
        val without = admin.call("POST", "/api/v1/payments", cash(seller))
        assertEquals(400, without.status, "${without.body}")
        assertTrue("Eolent.Validation.Required" in without.codes, "${without.body}")

        val key = "key-${f.unique()}"
        val body = cash(seller)
        val first = f.record(body, key)
        val repeat = f.record(body, key)
        assertEquals(201, repeat.status, "${repeat.body}")
        assertEquals(201, first.status, "${first.body}")
        assertEquals(first.id(), repeat.id(), "the first record again")
        val count =
            jdbc.queryForObject(
                "select count(*) from payments_payment where seller_id = ?",
                Int::class.java,
                PaymentsDatabase.bind(uuid(seller)),
            )
        assertEquals(1, count, "a repeat creates nothing")
        assertEquals(422, f.record(body + mapOf("amount" to 51), key).status, "the same key with another request")

        val noKeyRefund =
            admin.call(
                "POST",
                "/api/v1/payments/${first.id()}/refunds",
                mapOf(
                    "method" to "cash",
                    "paidAt" to f.now(),
                    "amount" to 5,
                ),
            )
        assertEquals(400, noKeyRefund.status)
        val noKeyReverse = admin.call("POST", "/api/v1/payments/${first.id()}/actions/reverse", mapOf("paidAt" to f.now()))
        assertEquals(400, noKeyReverse.status)
        val refundKey = "refund-${f.unique()}"
        val refundBody = mapOf("method" to "cash", "paidAt" to f.now(), "amount" to 5)
        val refund = f.refund(first.id(), refundBody, refundKey)
        assertEquals(refund.id(), f.refund(first.id(), refundBody, refundKey).id())
        assertEquals(
            1,
            jdbc.queryForObject(
                "select count(*) from payments_payment where kind = 'refund' and original_payment_id = ?",
                Int::class.java,
                PaymentsDatabase.bind(uuid(first.id())),
            ),
        )
    }

    @Test
    @Trait("requirement", "P1")
    fun `a payment is for a confirmed invoice of the same seller in the same currency`() {
        val seller = f.seller()
        val invoice = f.invoiceWithBalance(seller.id())
        assertEquals(201, f.pay(invoice, 10).status)

        val draft =
            f.ok(
                admin.post(
                    "/api/v1/invoices",
                    mapOf(
                        "sellerId" to seller.id(),
                        "customerCompanyId" to f.company().id(),
                        "issueDate" to "2026-12-15",
                    ),
                ),
            )
        val forDraft = f.record(cash(seller.id(), mapOf("invoiceId" to draft.id())))
        assertEquals(400, forDraft.status)
        assertTrue("Payments.Payment.InvoiceNotConfirmed" in forDraft.codes, "${forDraft.body}")
        assertTrue(
            "Payments.Payment.InvoiceNotConfirmed" in
                f
                    .record(
                        cash(
                            seller.id(),
                            mapOf(
                                "invoiceId" to
                                    java.util.UUID
                                        .randomUUID()
                                        .toString(),
                            ),
                        ),
                    ).codes,
        )

        val other = f.record(cash(f.seller().id(), mapOf("invoiceId" to invoice.id())))
        assertTrue("Payments.Payment.SellerMismatch" in other.codes, "${other.body}")
        val euro = f.record(cash(seller.id(), mapOf("invoiceId" to invoice.id(), "currency" to "EUR")))
        assertTrue("Payments.Payment.CurrencyMismatch" in euro.codes, "${euro.body}")
        assertEquals(listOf("/currency"), euro.pointers)
    }

    @Test
    @Trait("requirement", "H1")
    fun `the channel is the default of the method, a stated one wins, and a method without default needs one`() {
        val seller = f.seller().id()
        assertEquals("inPerson", f.record(cash(seller)).body["channel"])
        val transfer = f.record(cash(seller, mapOf("method" to "bankTransfer")))
        assertEquals("remote", transfer.body["channel"])
        assertEquals("postalCollection", f.record(cash(seller, mapOf("channel" to "postalCollection"))).body["channel"])
        val card = f.record(cash(seller, mapOf("method" to "card")))
        assertEquals(400, card.status)
        assertTrue("Payments.Payment.ChannelRequired" in card.codes, "${card.body}")
        assertEquals(201, f.record(cash(seller, mapOf("method" to "card", "channel" to "inPerson"))).status)
        for (method in listOf("qrPayment", "cashOnDelivery", "voucher", "cheque", "virtualAsset", "offset", "other")) {
            assertEquals(400, f.record(cash(seller, mapOf("method" to method))).status, "$method has no default")
        }
    }

    @Test
    @Trait("requirement", "H2")
    fun `the tenant changes the default of a method, none removes it, a wrong value is none and a change applies later`() {
        val seller = f.seller().id()
        val before = f.record(cash(seller, mapOf("channel" to "remote", "method" to "card")))
        assertEquals(201, before.status)
        try {
            setChannel("Card", "inPerson")
            assertEquals("inPerson", f.record(cash(seller, mapOf("method" to "card"))).body["channel"])
            assertEquals("remote", admin.get("/api/v1/payments/${before.id()}").body["channel"], "a change applies to later records only")

            setChannel("Cash", "none")
            assertEquals(400, f.record(cash(seller)).status, "none: the request has to name it")
            setChannel("Cash", "banana")
            assertEquals(400, f.record(cash(seller)).status, "a value that is not a channel is none")
            f.ok(admin.call("DELETE", "/api/v1/settings/Payments.DefaultChannel.Cash"), 204)
            assertEquals("inPerson", f.record(cash(seller)).body["channel"], "clearing brings back the declared default")
        } finally {
            admin.call("DELETE", "/api/v1/settings/Payments.DefaultChannel.Card")
            admin.call("DELETE", "/api/v1/settings/Payments.DefaultChannel.Cash")
        }
    }

    private fun setChannel(
        method: String,
        value: String,
    ) {
        val answer = admin.call("PUT", "/api/v1/settings/Payments.DefaultChannel.$method", mapOf("value" to value))
        assertEquals(200, answer.status, "${answer.body}")
    }

    private fun uuid(text: String) = java.util.UUID.fromString(text)

    @Test
    @Trait("requirement", "X2")
    fun `recording needs its permission and a caller`() {
        val seller = f.seller().id()
        val body = cash(seller)
        val denied = nobody.call("POST", "/api/v1/payments", body, headers = mapOf("Idempotency-Key" to "n-${f.unique()}"))
        assertEquals(403, denied.status)
        assertEquals(401, anonymous.call("POST", "/api/v1/payments", body, headers = mapOf("Idempotency-Key" to "a-${f.unique()}")).status)
        assertNotNull(f.record(body).id())
        assertFalse(denied.body.toString().contains(seller))
    }
}
