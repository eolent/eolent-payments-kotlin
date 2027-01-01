package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import tools.jackson.databind.JsonNode
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode

/** The `data` of the events of the module (PRD section 7). An optional value that is absent is left out. */
internal object PaymentEventData {
    private val factory = JsonNodeFactory.instance

    private fun ObjectNode.putIfPresent(
        name: String,
        value: Any?,
    ) {
        when (value) {
            null -> Unit
            is java.math.BigDecimal -> put(name, value)
            is Boolean -> put(name, value)
            is Long -> put(name, value)
            else -> put(name, value.toString())
        }
    }

    /** The data of `payments.payment.received`, `.refunded` and `.reversed` (K2): no person and no note. Amounts are signed. */
    fun record(p: Payment): JsonNode =
        factory.objectNode().apply {
            putIfPresent("paymentId", p.id)
            putIfPresent("sellerId", p.sellerId)
            putIfPresent("invoiceId", p.invoiceId)
            putIfPresent("invoiceNumber", p.invoiceNumber)
            putIfPresent("kind", p.kind)
            putIfPresent("method", p.method)
            putIfPresent("channel", p.channel)
            putIfPresent("paidAt", p.paidAt)
            putIfPresent("amount", p.amount)
            putIfPresent("currency", p.currency)
            putIfPresent("accountingAmount", p.accountingAmount)
            putIfPresent("accountingCurrency", p.accountingCurrency)
            putIfPresent("locationCode", p.locationCode)
            putIfPresent("registerCode", p.registerCode)
            putIfPresent("receiptNumber", p.receiptNumber)
            putIfPresent("recordedAtConfirmation", p.recordedAtConfirmation)
            putIfPresent("originalPaymentId", p.originalPaymentId)
        }

    /** The data of `payments.invoice.balance-changed` (B1). */
    fun balanceChanged(b: PaymentBalance): JsonNode =
        factory.objectNode().apply {
            putIfPresent("invoiceId", b.invoiceId)
            putIfPresent("state", b.state)
            putIfPresent("grandTotal", b.grandTotal)
            putIfPresent("paidAmount", b.paidAmount)
            putIfPresent("outstanding", b.outstanding)
            putIfPresent("currency", b.currency)
            putIfPresent("version", b.version)
            putIfPresent("creditedTotal", b.creditedTotal)
        }

    /**
     * The data of `payments.invoice.paid` (B1): the balance entered `paid` or `overpaid` with [record]; a credit note can do
     * that without one, and the three fields of the record are then left out.
     */
    fun invoicePaid(
        b: PaymentBalance,
        record: Payment?,
    ): JsonNode =
        factory.objectNode().apply {
            putIfPresent("invoiceId", b.invoiceId)
            putIfPresent("invoiceNumber", b.invoiceNumber)
            putIfPresent("sellerId", b.sellerId)
            putIfPresent("grandTotal", b.grandTotal)
            putIfPresent("paidAmount", b.paidAmount)
            putIfPresent("currency", b.currency)
            putIfPresent("paymentId", record?.id)
            putIfPresent("kind", record?.kind)
            putIfPresent("paidAt", record?.paidAt)
        }
}
