package com.eolentislabs.eolent.payments.contracts

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** The states of a balance, as other modules see them (PRD P5). Invoicing has no `overpaid` (PRD B2). */
public object PaymentBalanceStates {
    public const val UNPAID: String = "unpaid"
    public const val PARTLY_PAID: String = "partlyPaid"
    public const val PAID: String = "paid"
    public const val OVERPAID: String = "overpaid"
}

/** The events of the Payments module (PRD section 7) and the one it consumes. */
public object PaymentEvents {
    /** Money was received (kind `payment`). */
    public const val RECEIVED: String = "payments.payment.received"

    /** Money was given back for an earlier payment (kind `refund`). */
    public const val REFUNDED: String = "payments.payment.refunded"

    /** A record made by mistake was cancelled (kind `reversal`). */
    public const val REVERSED: String = "payments.payment.reversed"

    /** The balance of an invoice changed. */
    public const val BALANCE_CHANGED: String = "payments.invoice.balance-changed"

    /** The balance of an invoice entered `paid` or `overpaid`. */
    public const val INVOICE_PAID: String = "payments.invoice.paid"

    /** The event of Invoicing this module consumes (PRD P6, P7). */
    public const val INVOICE_CONFIRMED: String = "invoicing.invoice.confirmed"

    /** Consumed: a credit note was confirmed (B4). */
    public const val CREDIT_NOTE_CONFIRMED: String = "invoicing.credit-note.confirmed"
}

/**
 * A payment record as another module sees it (PRD K1). The amounts are signed: positive when the record adds to what the
 * seller holds, so the sum over the records of an invoice is the sum paid. The free note and the user who recorded it are
 * not part of it (K2). A record is never changed or deleted, so what this holds stays true.
 */
public data class PaymentInfo(
    val id: UUID,
    val sellerId: UUID,
    val invoiceId: UUID?,
    val invoiceNumber: String?,
    /** `payment`, `refund` or `reversal`. */
    val kind: String,
    val originalPaymentId: UUID?,
    val method: String,
    val channel: String,
    val paidAt: Instant,
    val amount: BigDecimal,
    val currency: String,
    val accountingAmount: BigDecimal,
    val accountingCurrency: String,
    val locationCode: String?,
    val registerCode: String?,
    val receiptNumber: String?,
    val recordedAtConfirmation: Boolean,
    val recordedAt: Instant,
)

/** The balance of an invoice as another module sees it (PRD K1, B3). */
public data class PaymentBalanceInfo(
    val invoiceId: UUID,
    val sellerId: UUID,
    val invoiceNumber: String?,
    val currency: String,
    val grandTotal: BigDecimal,
    val paidAmount: BigDecimal,
    /** What is still to be paid; zero when it is paid or overpaid. */
    val outstanding: BigDecimal,
    /** See [PaymentBalanceStates]. */
    val state: String,
    /** 1 when the balance comes into being, and one more with every change of the records. */
    val version: Long,
    val updatedAt: Instant,
    /** The credited total of the confirmed credit notes of the invoice, zero or negative (B4). */
    val creditedTotal: BigDecimal = BigDecimal.ZERO,
    /** The grand total plus the credited total. */
    val amountDue: BigDecimal = grandTotal.add(creditedTotal),
)

/** Reads the payment records of the current tenant (PRD K1). Records are never deleted, so an id that was handed out stays valid. */
public interface PaymentLookup {
    public fun get(id: UUID): PaymentInfo?

    /** Every record of an invoice (payments, refunds and reversals), oldest `paidAt` first. */
    public fun listByInvoice(invoiceId: UUID): List<PaymentInfo>
}

/** Reads the balances of invoices in the current tenant (PRD K1, B3). An invoice that has no balance yet (PRD P6) has none to return. */
public interface PaymentBalanceLookup {
    public fun get(invoiceId: UUID): PaymentBalanceInfo?

    /** The balances of many invoices at once; an invoice without a balance is left out. */
    public fun getMany(invoiceIds: Collection<UUID>): List<PaymentBalanceInfo>
}
