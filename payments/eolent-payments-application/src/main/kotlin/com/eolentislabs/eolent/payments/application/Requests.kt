package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.payments.domain.MoneyRules
import com.eolentislabs.eolent.payments.domain.PaymentChannels
import com.eolentislabs.eolent.payments.domain.PaymentMethods
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** What a client sends to record a payment (PRD R1). A null channel is the default of the method (H1). */
public data class RecordPayment(
    val sellerId: UUID?,
    val method: String?,
    /** When the money was received, or when the payment order was given if that was earlier (R2). */
    val paidAt: Instant?,
    val amount: BigDecimal?,
    val currency: String?,
    val invoiceId: UUID? = null,
    val channel: String? = null,
    /** Only for a payment without an invoice in another currency than the seller's accounting currency (R3). */
    val accountingAmount: BigDecimal? = null,
    val locationCode: String? = null,
    val registerCode: String? = null,
    val receiptNumber: String? = null,
    val note: String? = null,
)

/** What a client sends to refund a payment (PRD P3). The amount is positive; the record keeps it negative. */
public data class RefundPayment(
    val method: String?,
    val paidAt: Instant?,
    val amount: BigDecimal?,
    val channel: String? = null,
    val locationCode: String? = null,
    val registerCode: String? = null,
    val receiptNumber: String? = null,
    val note: String? = null,
)

/** What a client sends to reverse a payment or a refund (PRD P2). */
public data class ReversePayment(
    val paidAt: Instant?,
    val note: String? = null,
)

/** The limits of the columns (ERD section 3), one number per rule. */
public object PaymentRules {
    public const val MAX_CODE_LENGTH: Int = 50
    public const val MAX_NOTE_LENGTH: Int = 1000
    private val currency = Regex("^[A-Z]{3}$")

    /** Whether the text is an ISO 4217 code in upper case. */
    public fun isCurrency(code: String?): Boolean = code != null && currency.matches(code)
}

private fun Violations.amount(
    field: String,
    value: BigDecimal?,
) {
    if (required(field, value)) {
        check(field, value!!.signum() > 0 && value <= MoneyRules.max && MoneyRules.hasValidDecimals(value))
    }
}

private fun Violations.codes(
    location: String?,
    register: String?,
    receipt: String?,
    note: String?,
) {
    tooLong("locationCode", location, PaymentRules.MAX_CODE_LENGTH)
    tooLong("registerCode", register, PaymentRules.MAX_CODE_LENGTH)
    tooLong("receiptNumber", receipt, PaymentRules.MAX_CODE_LENGTH)
    tooLong("note", note, PaymentRules.MAX_NOTE_LENGTH)
}

/** The rules of a new payment that need no other data (R1). */
internal fun RecordPayment.validate() {
    val v = Violations()
    v.required("sellerId", sellerId)
    v.check("method", PaymentMethods.isValid(method))
    v.required("paidAt", paidAt)
    v.amount("amount", amount)
    v.check("currency", PaymentRules.isCurrency(currency))
    v.check("channel", channel == null || PaymentChannels.isValid(channel))
    if (accountingAmount != null) v.amount("accountingAmount", accountingAmount)
    v.codes(locationCode, registerCode, receiptNumber, note)
    v.throwIfAny()
}

/** The rules of a refund that need no other data (P3). */
internal fun RefundPayment.validate() {
    val v = Violations()
    v.check("method", PaymentMethods.isValid(method))
    v.required("paidAt", paidAt)
    v.amount("amount", amount)
    v.check("channel", channel == null || PaymentChannels.isValid(channel))
    v.codes(locationCode, registerCode, receiptNumber, note)
    v.throwIfAny()
}

/** The rules of a reversal that need no other data (P2). */
internal fun ReversePayment.validate() {
    val v = Violations()
    v.required("paidAt", paidAt)
    v.tooLong("note", note, PaymentRules.MAX_NOTE_LENGTH)
    v.throwIfAny()
}
