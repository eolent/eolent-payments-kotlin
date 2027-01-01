package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/**
 * A payment as the API shows it. A record never changes, so it has no `version`; `id`, `createdAt` and `updatedAt` are on
 * every persisted resource (spec/api-conventions.md section 4), and both timestamps are the time it was recorded. The amounts
 * are signed (PRD section 3).
 */
public data class PaymentResponse(
    val id: UUID,
    val sellerId: UUID,
    val invoiceId: UUID?,
    val invoiceNumber: String?,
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
    val note: String?,
    val recordedAtConfirmation: Boolean,
    val recordedBy: UUID?,
    val recordedAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** One payment record with the refunds and the reversal that point at it (PRD A1). The lists do not carry them. */
public data class PaymentDetailResponse(
    val id: UUID,
    val sellerId: UUID,
    val invoiceId: UUID?,
    val invoiceNumber: String?,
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
    val note: String?,
    val recordedAtConfirmation: Boolean,
    val recordedBy: UUID?,
    val recordedAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
    val refunds: List<PaymentResponse>,
    val reversal: PaymentResponse?,
)

/**
 * The balance of an invoice (PRD section 3). Its `id` is the invoice's. `version` starts at 1 and grows with every change of
 * the records; it is not an entity tag, because a client never writes a balance. `outstanding` is zero when the invoice is
 * paid or overpaid.
 */
public data class PaymentBalanceResponse(
    val id: UUID,
    val invoiceId: UUID,
    val sellerId: UUID,
    val invoiceNumber: String?,
    val currency: String,
    val grandTotal: BigDecimal,
    val paidAmount: BigDecimal,
    val outstanding: BigDecimal,
    val state: String,
    val version: Long,
    val createdAt: Instant,
    val updatedAt: Instant,
    val creditedTotal: BigDecimal,
    val amountDue: BigDecimal,
)

internal fun show(p: Payment) =
    PaymentResponse(
        p.id,
        p.sellerId,
        p.invoiceId,
        p.invoiceNumber,
        p.kind,
        p.originalPaymentId,
        p.method,
        p.channel,
        p.paidAt,
        p.amount,
        p.currency,
        p.accountingAmount,
        p.accountingCurrency,
        p.locationCode,
        p.registerCode,
        p.receiptNumber,
        p.note,
        p.recordedAtConfirmation,
        p.recordedBy,
        p.recordedAt,
        p.recordedAt,
        p.recordedAt,
    )

internal fun detail(
    r: PaymentResponse,
    refunds: List<PaymentResponse>,
    reversal: PaymentResponse?,
) = PaymentDetailResponse(
    r.id,
    r.sellerId,
    r.invoiceId,
    r.invoiceNumber,
    r.kind,
    r.originalPaymentId,
    r.method,
    r.channel,
    r.paidAt,
    r.amount,
    r.currency,
    r.accountingAmount,
    r.accountingCurrency,
    r.locationCode,
    r.registerCode,
    r.receiptNumber,
    r.note,
    r.recordedAtConfirmation,
    r.recordedBy,
    r.recordedAt,
    r.createdAt,
    r.updatedAt,
    refunds,
    reversal,
)

internal fun show(b: PaymentBalance) =
    PaymentBalanceResponse(
        b.invoiceId,
        b.invoiceId,
        b.sellerId,
        b.invoiceNumber,
        b.currency,
        b.grandTotal,
        b.paidAmount,
        b.outstanding,
        b.state,
        b.version,
        b.createdAt,
        b.updatedAt,
        b.creditedTotal,
        b.amountDue,
    )
