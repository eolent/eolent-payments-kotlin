package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import java.time.Instant
import java.util.UUID

/** A page of a list: [items], and whether more follow. */
public data class Page<T>(
    val items: List<T>,
    val hasMore: Boolean,
)

/** The position after which the next page of payments starts: the last item of the previous page. */
public data class PaymentPosition(
    val paidAt: Instant,
    val id: UUID,
)

/**
 * What a list of payments is narrowed to (PRD A1); every value is optional. The bounds of `paidAt` are those of
 * `filter[paidAt][gte]` and its three siblings.
 */
public data class PaymentFilter(
    val sellerId: UUID? = null,
    val invoiceId: UUID? = null,
    val kind: String? = null,
    val method: String? = null,
    val channel: String? = null,
    val paidAtGte: Instant? = null,
    val paidAtGt: Instant? = null,
    val paidAtLte: Instant? = null,
    val paidAtLt: Instant? = null,
)

/** What a list of balances is narrowed to (PRD section 9). */
public data class BalanceFilter(
    val invoiceId: UUID? = null,
    val state: String? = null,
)

/** Every read and write happens in the current tenant. `flush` sends what was written to the database now. */
public interface PaymentStore {
    public fun flush()

    public fun find(id: UUID): Payment?

    /** A page ordered by `paidAt` and then id, in the direction asked for. */
    public fun list(
        limit: Int,
        after: PaymentPosition?,
        descending: Boolean,
        filter: PaymentFilter,
    ): Page<Payment>

    public fun count(filter: PaymentFilter): Long

    /** Every record of an invoice, oldest `paidAt` first. */
    public fun listByInvoice(invoiceId: UUID): List<Payment>

    /** Adds a payment; it is saved with the unit of work. */
    public fun add(payment: Payment)

    /** The records that point at any of the given records (their refunds and reversals), ordered by sequence. */
    public fun listPointingAt(originalIds: Collection<UUID>): List<Payment>

    /** Whether the invoice already has its record made at confirmation (PRD P7), reversed or not. */
    public fun hasConfirmationRecord(invoiceId: UUID): Boolean
}

/** The persistence of balances. */
public interface PaymentBalanceStore {
    public fun flush()

    /**
     * One balance, read for a change: [save] writes back what was changed on it, and loses a race against another
     * change of the same row ([com.eolentislabs.eolent.kernel.persistence.ConcurrencyConflictException]).
     */
    public fun findForUpdate(invoiceId: UUID): PaymentBalance?

    public fun find(invoiceId: UUID): PaymentBalance?

    /** The balances of the given invoices; an invoice without one is left out. */
    public fun findMany(invoiceIds: Collection<UUID>): List<PaymentBalance>

    /** A page ordered by invoice. */
    public fun list(
        limit: Int,
        after: UUID?,
        descending: Boolean,
        filter: BalanceFilter,
    ): Page<PaymentBalance>

    public fun count(filter: BalanceFilter): Long

    public fun add(balance: PaymentBalance)

    public fun save(balance: PaymentBalance)
}
