package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentState
import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentStates
import com.eolentislabs.eolent.kernel.events.EventEnvelope
import com.eolentislabs.eolent.kernel.outbox.EventSubscriber
import com.eolentislabs.eolent.payments.contracts.PaymentEvents
import com.eolentislabs.eolent.payments.domain.BalanceStates
import java.time.Instant
import java.util.UUID

/**
 * Handles `invoicing.invoice.confirmed` (PRD P6, P7). The event names the invoice; what the record needs is read from the
 * lookup, which is the invoice as it was confirmed. Delivery is at least once, so a repeat must change nothing
 * (see [PaymentService.handleInvoiceConfirmed]).
 */
public class InvoiceConfirmedSubscriber(
    private val service: PaymentService,
) : EventSubscriber {
    override val eventTypes: Set<String> = setOf(PaymentEvents.INVOICE_CONFIRMED)

    override fun handle(envelope: EventEnvelope) {
        val data = envelope.data
        val invoiceId =
            data.get("invoiceId")?.asString()?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?: error("The event ${PaymentEvents.INVOICE_CONFIRMED} carries no invoiceId.")
        // The confirmation time when the event carries it, else the time of the event (when the change was committed).
        val confirmedAt = data.get("confirmedAt")?.asString()?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: envelope.time
        service.handleInvoiceConfirmed(invoiceId, confirmedAt)
    }
}

/** Handles `invoicing.credit-note.confirmed` (PRD B4): the event names the corrected invoice. */
public class CreditNoteConfirmedSubscriber(
    private val service: PaymentService,
) : EventSubscriber {
    override val eventTypes: Set<String> = setOf(PaymentEvents.CREDIT_NOTE_CONFIRMED)

    override fun handle(envelope: EventEnvelope) {
        val invoiceId =
            envelope.data
                .get("correctedInvoiceId")
                ?.asString()
                ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                ?: error("The event ${PaymentEvents.CREDIT_NOTE_CONFIRMED} carries no correctedInvoiceId.")
        service.handleCreditNoteConfirmed(invoiceId)
    }
}

/**
 * Tells Invoicing the paid state (PRD B2) after every `payments.invoice.balance-changed`, through the write operation of
 * the Invoicing contracts. It is a subscriber of the outbox, so records and balances do not depend on the write: when the
 * host has not granted it, or the call fails, the exception makes the dispatcher deliver the event again later, and no
 * record is lost or refused. The balance's version makes repeats and reordering harmless. `overpaid` is sent as `paid`,
 * with the paid amount.
 */
public class InvoicePaymentStateSubscriber(
    private val target: () -> InvoicePaymentState?,
) : EventSubscriber {
    private val logger: System.Logger = System.getLogger(InvoicePaymentStateSubscriber::class.java.name)

    override val eventTypes: Set<String> = setOf(PaymentEvents.BALANCE_CHANGED)

    override fun handle(envelope: EventEnvelope) {
        val data = envelope.data
        val invoiceId = UUID.fromString(data.get("invoiceId").asString())
        val state = data.get("state").asString()
        val paidAmount = data.get("paidAmount").decimalValue()
        val version = data.get("version").asLong()
        val sink = target() ?: error("Invoicing offers no payment state write; the event is delivered again later.")
        val sent = if (state == BalanceStates.OVERPAID) InvoicePaymentStates.PAID else state
        try {
            sink.update(invoiceId, sent, paidAmount, version)
        } catch (refused: IllegalStateException) {
            // The host has not granted the write (eolent.invoicing.accepts-payment-state): nothing is lost, the event is retried.
            logger.log(
                System.Logger.Level.WARNING,
                "The payment state of invoice $invoiceId cannot be written to Invoicing: ${refused.message} The delivery is retried.",
            )
            throw refused
        }
    }
}
