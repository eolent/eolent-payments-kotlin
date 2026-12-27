package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.kernel.outbox.OutboxDispatcher
import org.springframework.jdbc.core.JdbcTemplate
import java.math.BigDecimal
import kotlin.test.assertEquals

/**
 * What the tests of the module build through the API of the host: companies, sellers, confirmed invoices, payments, and the
 * delivery of the outbox (the dispatch loop is off in the tests, so a test says when events are delivered).
 */
class Fixtures(
    val admin: PrincipalCaller,
    private val dispatcher: OutboxDispatcher,
    val jdbc: JdbcTemplate,
) {
    private var counter = 0

    fun unique() = "${System.nanoTime()}-${counter++}"

    fun ok(
        answer: Answer,
        status: Int = 201,
    ): Answer = answer.also { assertEquals(status, it.status, "${it.body}") }

    fun company() = ok(admin.post("/api/v1/companies", mapOf("name" to "Co ${unique()}", "kind" to "legalEntity")))

    fun seller(): Answer {
        val created = ok(admin.post("/api/v1/sellers", mapOf("companyId" to company().id(), "defaultCurrency" to "CZK")))
        return ok(
            admin.post(
                "/api/v1/sellers/${created.id()}/series",
                mapOf("format" to "{yyyy}{counter:0000}", "firstCounter" to 1),
                created.etag,
            ),
        )
    }

    fun rate() = ok(admin.post("/api/v1/tax-rates", mapOf("name" to "VAT ${unique()}", "ratePercent" to 21)))

    /**
     * A confirmed invoice of one line: [unitPrice] with 21 % VAT, so 100 is a grand total of 121.00. The event of its
     * confirmation is not delivered yet.
     */
    fun invoice(
        sellerId: String = seller().id(),
        unitPrice: Int = 100,
        currency: String? = null,
        conversionRate: Int? = null,
        paymentMethod: String? = null,
        paidAtConfirmation: Boolean = false,
    ): Answer {
        val body =
            mutableMapOf<String, Any?>(
                "sellerId" to sellerId,
                "customerCompanyId" to company().id(),
                "issueDate" to "2026-12-15",
                "paymentMethod" to (paymentMethod ?: if (paidAtConfirmation) "cash" else "bankTransfer"),
                "paidAtConfirmation" to paidAtConfirmation,
            )
        currency?.let { body["currency"] = it }
        conversionRate?.let { body["conversionRate"] = it }
        val draft = ok(admin.post("/api/v1/invoices", body))
        val withLine =
            ok(
                admin.post(
                    "/api/v1/invoices/${draft.id()}/lines",
                    mapOf("taxRateId" to rate().id(), "narration" to "Work", "quantity" to 1, "unitPrice" to unitPrice),
                    draft.etag,
                ),
            )
        return ok(admin.post("/api/v1/invoices/${draft.id()}/confirm", null, withLine.etag), 200)
    }

    /** An invoice whose confirmation event is delivered: its balance exists at version 1. */
    fun invoiceWithBalance(
        sellerId: String = seller().id(),
        unitPrice: Int = 100,
        currency: String? = null,
        conversionRate: Int? = null,
    ): Answer = invoice(sellerId, unitPrice, currency, conversionRate).also { deliver() }

    /** Delivers every event that is due, until none is: the events of a delivery are delivered in the next round. */
    fun deliver() {
        var rounds = 0
        while (dispatcher.dispatchDue() > 0) check(++rounds < MAX_ROUNDS) { "The outbox does not settle." }
    }

    fun record(
        body: Map<String, Any?>,
        key: String = "k-${unique()}",
    ): Answer = admin.call("POST", "/api/v1/payments", body, headers = mapOf("Idempotency-Key" to key))

    fun refund(
        paymentId: String,
        body: Map<String, Any?>,
        key: String = "k-${unique()}",
    ): Answer = admin.call("POST", "/api/v1/payments/$paymentId/refunds", body, headers = mapOf("Idempotency-Key" to key))

    fun reverse(
        paymentId: String,
        body: Map<String, Any?> = mapOf("paidAt" to now()),
        key: String = "k-${unique()}",
    ): Answer = admin.call("POST", "/api/v1/payments/$paymentId/actions/reverse", body, headers = mapOf("Idempotency-Key" to key))

    fun now(): String =
        java.time.Instant
            .now()
            .toString()

    /** A payment of an invoice by bank transfer (channel from the default of the method). */
    fun pay(
        invoice: Answer,
        amount: Any,
        method: String = "bankTransfer",
    ): Answer =
        record(
            mapOf(
                "sellerId" to invoice.body["sellerId"],
                "invoiceId" to invoice.id(),
                "method" to method,
                "paidAt" to now(),
                "amount" to amount,
                "currency" to invoice.body["currency"],
            ),
        )

    fun balance(invoiceId: String): Answer = admin.get("/api/v1/payment-balances/$invoiceId")

    fun money(value: Any?): BigDecimal = BigDecimal(value.toString())

    /** The events of the outbox of the given type about the given subject. */
    fun events(
        type: String,
        subject: String,
    ): List<String> =
        jdbc.queryForList("select json from eolent_outbox where type = ?", String::class.java, type).filterNotNull().filter {
            it.contains(subject)
        }

    private companion object {
        const val MAX_ROUNDS = 50
    }
}
