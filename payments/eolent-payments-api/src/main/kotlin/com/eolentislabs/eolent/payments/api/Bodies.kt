package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.payments.application.RecordPayment
import com.eolentislabs.eolent.payments.application.RefundPayment
import com.eolentislabs.eolent.payments.application.ReversePayment
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.UUID

/** The body of `paymentsPaymentsRecord` (PRD R1). `paidAt` has any offset (R2). */
public data class RecordPaymentBody(
    val sellerId: UUID?,
    val method: String?,
    val paidAt: OffsetDateTime?,
    val amount: BigDecimal?,
    val currency: String?,
    val invoiceId: UUID? = null,
    val channel: String? = null,
    val accountingAmount: BigDecimal? = null,
    val locationCode: String? = null,
    val registerCode: String? = null,
    val receiptNumber: String? = null,
    val note: String? = null,
) {
    internal fun toRequest() =
        RecordPayment(
            sellerId,
            method,
            paidAt?.toInstant(),
            amount,
            currency,
            invoiceId,
            channel,
            accountingAmount,
            locationCode,
            registerCode,
            receiptNumber,
            note,
        )
}

/** The body of `paymentsPaymentsRefund` (P3). The amount is positive. */
public data class RefundPaymentBody(
    val method: String?,
    val paidAt: OffsetDateTime?,
    val amount: BigDecimal?,
    val channel: String? = null,
    val locationCode: String? = null,
    val registerCode: String? = null,
    val receiptNumber: String? = null,
    val note: String? = null,
) {
    internal fun toRequest() = RefundPayment(method, paidAt?.toInstant(), amount, channel, locationCode, registerCode, receiptNumber, note)
}

/** The body of `paymentsPaymentsReverse` (P2). */
public data class ReversePaymentBody(
    val paidAt: OffsetDateTime?,
    val note: String? = null,
) {
    internal fun toRequest() = ReversePayment(paidAt?.toInstant(), note)
}
