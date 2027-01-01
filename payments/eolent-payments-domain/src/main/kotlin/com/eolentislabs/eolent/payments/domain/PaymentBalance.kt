package com.eolentislabs.eolent.payments.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** The states of a balance (PRD P5). */
public object BalanceStates {
    public const val UNPAID: String = "unpaid"
    public const val PARTLY_PAID: String = "partlyPaid"

    /** Exactly the grand total is paid; an invoice with a grand total of zero is paid. */
    public const val PAID: String = "paid"
    public const val OVERPAID: String = "overpaid"

    /**
     * The state for what is due (the grand total plus the credited total) and the sum of the signed amounts of the records
     * (PRD P5).
     */
    public fun of(
        amountDue: BigDecimal,
        paidAmount: BigDecimal,
    ): String =
        when {
            paidAmount.compareTo(amountDue) == 0 -> PAID

            // Nothing is owed and nothing was paid, also where old credit notes took off more than the invoice had.
            paidAmount.signum() == 0 && amountDue.signum() < 0 -> PAID

            paidAmount > amountDue -> OVERPAID

            paidAmount.signum() > 0 -> PARTLY_PAID

            else -> UNPAID
        }
}

/**
 * What one invoice still owes (PRD section 3): its grand total, the sum of the signed amounts of its records, the state
 * and a version that starts at 1 when the balance comes into being and grows by one with every change of the records
 * (B1, B2). It is computed from the records and never written by a client. It exists only from the first record of the
 * invoice (P6). The version is also the concurrency token, so two records of one invoice saved at the same time cannot
 * both be applied to the same version (X1). The invoice is held by id (hub ADR 0009); the balance's id is the invoice's.
 */
public class PaymentBalance private constructor(
    public val invoiceId: UUID,
    public val sellerId: UUID,
    public val invoiceNumber: String?,
    public val currency: String,
    public val grandTotal: BigDecimal,
    public val createdAt: Instant,
) {
    /** The sum of the signed amounts of the records of the invoice. */
    public var paidAmount: BigDecimal = BigDecimal.ZERO.setScale(MoneyRules.DECIMALS)
        private set

    /** See [BalanceStates]. */
    public var state: String = BalanceStates.UNPAID
        private set

    /** 1 when the balance comes into being, and one more with every change. */
    public var version: Long = 0
        private set

    public var updatedAt: Instant = createdAt
        private set

    /** The credited total of the confirmed credit notes of the invoice, zero or negative (B4). */
    public var creditedTotal: BigDecimal = BigDecimal.ZERO.setScale(MoneyRules.DECIMALS)
        private set

    /** What the invoice asks for after its credit notes. */
    public val amountDue: BigDecimal get() = grandTotal.add(creditedTotal)

    /** What is still to be paid; zero when the invoice is paid or overpaid, because the surplus is shown by [paidAmount]. */
    public val outstanding: BigDecimal get() = amountDue.subtract(paidAmount).max(BigDecimal.ZERO)

    /** Adds the signed amount of a new record: the sum, the state and the version move together. */
    public fun apply(
        signedAmount: BigDecimal,
        now: Instant,
    ) {
        change(signedAmount, now, version + 1)
    }

    /**
     * Takes the credited total of the invoice (B4). A different one is a change of the balance: the state and the version
     * move; the same one changes nothing and answers false.
     */
    public fun credit(
        total: BigDecimal,
        now: Instant,
    ): Boolean {
        if (total.compareTo(creditedTotal) == 0) return false
        creditedTotal = total
        change(BigDecimal.ZERO, now, version + 1)
        return true
    }

    private fun change(
        signedAmount: BigDecimal,
        now: Instant,
        newVersion: Long,
    ) {
        paidAmount = paidAmount.add(signedAmount)
        state = BalanceStates.of(amountDue, paidAmount)
        version = newVersion
        updatedAt = now
    }

    public companion object {
        /** Opens the balance of an invoice with its first record: version 1. */
        public fun open(
            invoiceId: UUID,
            sellerId: UUID,
            invoiceNumber: String?,
            currency: String,
            grandTotal: BigDecimal,
            firstAmount: BigDecimal,
            now: Instant,
            creditedTotal: BigDecimal = BigDecimal.ZERO,
        ): PaymentBalance {
            require(currency.isNotEmpty()) { "A currency is not empty." }
            return PaymentBalance(invoiceId, sellerId, invoiceNumber, currency, grandTotal, now).also {
                it.creditedTotal = creditedTotal.setScale(MoneyRules.DECIMALS)
                it.change(firstAmount, now, 1)
            }
        }

        /** A balance as the store read it. */
        public fun restore(
            invoiceId: UUID,
            sellerId: UUID,
            invoiceNumber: String?,
            currency: String,
            grandTotal: BigDecimal,
            paidAmount: BigDecimal,
            state: String,
            version: Long,
            createdAt: Instant,
            updatedAt: Instant,
            creditedTotal: BigDecimal = BigDecimal.ZERO,
        ): PaymentBalance =
            PaymentBalance(invoiceId, sellerId, invoiceNumber, currency, grandTotal, createdAt).also {
                it.paidAmount = paidAmount
                it.creditedTotal = creditedTotal
                it.state = state
                it.version = version
                it.updatedAt = updatedAt
            }
    }
}
