package com.eolentislabs.eolent.payments.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * One recorded movement of money for a seller (PRD section 3). It is immutable: a mistake is cancelled by a reversal,
 * which is a new record (P2). The invoice, the seller and the original payment are held by id, with no foreign key to
 * another module (hub ADR 0009).
 */
public data class Payment(
    val id: UUID,
    val sellerId: UUID,
    /** The invoice the record is for, or null. */
    val invoiceId: UUID?,
    /** The document number of the invoice when the record was made, or null. */
    val invoiceNumber: String?,
    /** See [PaymentKinds]. */
    val kind: String,
    /** For a refund or a reversal, the record it points at. */
    val originalPaymentId: UUID?,
    /**
     * For a refund or a reversal, its place among the records that point at the same original: 1 for the first, 2 for the
     * next. A payment has none. The database holds it unique per original, so two requests that read the same records
     * cannot both be saved: the second one loses (PRD X1).
     */
    val sequence: Int?,
    /** See [PaymentMethods]. */
    val method: String,
    /** See [PaymentChannels]. */
    val channel: String,
    /** When the money was received (R2). */
    val paidAt: Instant,
    /** The amount, signed as in PRD section 3: positive when the record adds to what the seller holds. */
    val amount: BigDecimal,
    /** ISO 4217. */
    val currency: String,
    /** The amount in the accounting currency of the seller, with the same sign (R3). */
    val accountingAmount: BigDecimal,
    val accountingCurrency: String,
    val locationCode: String?,
    val registerCode: String?,
    val receiptNumber: String?,
    /** A free note. It is never part of an event (K2). */
    val note: String?,
    /** Whether the record was made when the invoice was confirmed (P7). */
    val recordedAtConfirmation: Boolean,
    val recordedBy: UUID?,
    val recordedAt: Instant,
) {
    public companion object {
        /** The accounting amount of a payment for an invoice: `amount × rate`, rounded half away from zero (R3). */
        public fun accountingAmountFor(
            amount: BigDecimal,
            conversionRate: BigDecimal,
        ): BigDecimal = MoneyRules.round(amount.multiply(conversionRate))
    }
}
