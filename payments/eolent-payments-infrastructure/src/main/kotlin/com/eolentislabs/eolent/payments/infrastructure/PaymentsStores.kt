package com.eolentislabs.eolent.payments.infrastructure

import com.eolentislabs.eolent.kernel.persistence.ConcurrencyConflictException
import com.eolentislabs.eolent.payments.application.BalanceFilter
import com.eolentislabs.eolent.payments.application.Page
import com.eolentislabs.eolent.payments.application.PaymentBalanceStore
import com.eolentislabs.eolent.payments.application.PaymentFilter
import com.eolentislabs.eolent.payments.application.PaymentPosition
import com.eolentislabs.eolent.payments.application.PaymentStore
import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import com.eolentislabs.eolent.payments.domain.PaymentKinds
import jakarta.persistence.EntityManager
import java.util.UUID

/** The stores of the module on JPA, built over the application's [EntityManager]. Every statement is confined to the current tenant. */
public class PaymentsStores(
    em: EntityManager,
) {
    public val payments: PaymentStore = JpaPaymentStore(em)
    public val balances: PaymentBalanceStore = JpaBalanceStore(em)
}

private fun <T> EntityManager.query(
    jpql: String,
    type: Class<T>,
    vararg parameters: Pair<String, Any?>,
    limit: Int? = null,
): List<T> {
    val query = createQuery(jpql, type)
    parameters.forEach { (name, value) -> query.setParameter(name, value) }
    limit?.let { query.setMaxResults(it) }
    return query.resultList
}

private class Conditions {
    val clauses = mutableListOf<String>()
    val values = mutableListOf<Pair<String, Any?>>()

    fun add(
        clause: String,
        name: String,
        value: Any?,
    ) {
        if (value == null) return
        clauses += clause
        values += name to value
    }

    fun where(): String = if (clauses.isEmpty()) "" else " where " + clauses.joinToString(" and ")
}

internal class JpaPaymentStore(
    private val em: EntityManager,
) : PaymentStore {
    override fun flush() = em.flush()

    override fun find(id: UUID): Payment? = em.find(PaymentRow::class.java, id)?.let(::toDomain)

    override fun list(
        limit: Int,
        after: PaymentPosition?,
        descending: Boolean,
        filter: PaymentFilter,
    ): Page<Payment> {
        val c = conditions(filter)
        if (after != null) {
            val op = if (descending) "<" else ">"
            c.clauses += "(r.paidAt $op :afterAt or (r.paidAt = :afterAt and r.id $op :afterId))"
            c.values += "afterAt" to after.paidAt
            c.values += "afterId" to after.id
        }
        val direction = if (descending) "desc" else "asc"
        val rows =
            em.query(
                "select r from PaymentRow r${c.where()} order by r.paidAt $direction, r.id $direction",
                PaymentRow::class.java,
                *c.values.toTypedArray(),
                limit = limit + 1,
            )
        return Page(rows.take(limit).map(::toDomain), rows.size > limit)
    }

    override fun count(filter: PaymentFilter): Long {
        val c = conditions(filter)
        return em.query("select count(r) from PaymentRow r${c.where()}", Long::class.javaObjectType, *c.values.toTypedArray()).single()
    }

    override fun listByInvoice(invoiceId: UUID): List<Payment> =
        em
            .query(
                "select r from PaymentRow r where r.invoiceId = :i order by r.paidAt, r.id",
                PaymentRow::class.java,
                "i" to invoiceId,
            ).map(::toDomain)

    override fun add(payment: Payment) {
        em.persist(toRow(payment))
    }

    override fun listPointingAt(originalIds: Collection<UUID>): List<Payment> =
        if (originalIds.isEmpty()) {
            emptyList()
        } else {
            em
                .query(
                    "select r from PaymentRow r where r.originalPaymentId in :ids order by r.sequenceNo, r.id",
                    PaymentRow::class.java,
                    "ids" to originalIds,
                ).map(::toDomain)
        }

    override fun hasConfirmationRecord(invoiceId: UUID): Boolean =
        em
            .query(
                "select r.id from PaymentRow r where r.invoiceId = :i and r.recordedAtConfirmation = true",
                UUID::class.java,
                "i" to invoiceId,
                limit = 1,
            ).isNotEmpty()

    private fun conditions(filter: PaymentFilter): Conditions {
        val c = Conditions()
        c.add("r.sellerId = :seller", "seller", filter.sellerId)
        c.add("r.invoiceId = :invoice", "invoice", filter.invoiceId)
        c.add("r.kind = :kind", "kind", filter.kind)
        c.add("r.method = :method", "method", filter.method)
        c.add("r.channel = :channel", "channel", filter.channel)
        c.add("r.paidAt >= :gte", "gte", filter.paidAtGte)
        c.add("r.paidAt > :gt", "gt", filter.paidAtGt)
        c.add("r.paidAt <= :lte", "lte", filter.paidAtLte)
        c.add("r.paidAt < :lt", "lt", filter.paidAtLt)
        return c
    }

    private fun toRow(p: Payment) =
        PaymentRow(
            id = p.id,
            sellerId = p.sellerId,
            invoiceId = p.invoiceId,
            invoiceNumber = p.invoiceNumber,
            kind = p.kind,
            originalPaymentId = p.originalPaymentId,
            sequenceNo = p.sequence,
            method = p.method,
            channel = p.channel,
            paidAt = p.paidAt,
            amount = p.amount,
            currency = p.currency,
            accountingAmount = p.accountingAmount,
            accountingCurrency = p.accountingCurrency,
            locationCode = p.locationCode,
            registerCode = p.registerCode,
            receiptNumber = p.receiptNumber,
            note = p.note,
            recordedAtConfirmation = p.recordedAtConfirmation,
            recordedBy = p.recordedBy,
            recordedAt = p.recordedAt,
            reversalMarker = if (p.kind == PaymentKinds.REVERSAL) true else null,
            confirmationMarker = if (p.recordedAtConfirmation) true else null,
        )

    private fun toDomain(r: PaymentRow) =
        Payment(
            id = r.id,
            sellerId = r.sellerId,
            invoiceId = r.invoiceId,
            invoiceNumber = r.invoiceNumber,
            kind = r.kind,
            originalPaymentId = r.originalPaymentId,
            sequence = r.sequenceNo,
            method = r.method,
            channel = r.channel,
            paidAt = r.paidAt,
            amount = r.amount,
            currency = r.currency,
            accountingAmount = r.accountingAmount,
            accountingCurrency = r.accountingCurrency,
            locationCode = r.locationCode,
            registerCode = r.registerCode,
            receiptNumber = r.receiptNumber,
            note = r.note,
            recordedAtConfirmation = r.recordedAtConfirmation,
            recordedBy = r.recordedBy,
            recordedAt = r.recordedAt,
        )
}

internal class JpaBalanceStore(
    private val em: EntityManager,
) : PaymentBalanceStore {
    override fun flush() = em.flush()

    override fun findForUpdate(invoiceId: UUID): PaymentBalance? = find(invoiceId)

    override fun find(invoiceId: UUID): PaymentBalance? = em.find(BalanceRow::class.java, invoiceId)?.let(::toDomain)

    override fun findMany(invoiceIds: Collection<UUID>): List<PaymentBalance> =
        if (invoiceIds.isEmpty()) {
            emptyList()
        } else {
            em.query("select r from BalanceRow r where r.invoiceId in :ids", BalanceRow::class.java, "ids" to invoiceIds).map(::toDomain)
        }

    override fun list(
        limit: Int,
        after: UUID?,
        descending: Boolean,
        filter: BalanceFilter,
    ): Page<PaymentBalance> {
        val c = conditions(filter)
        if (after != null) {
            c.add(if (descending) "r.invoiceId < :after" else "r.invoiceId > :after", "after", after)
        }
        val direction = if (descending) "desc" else "asc"
        val rows =
            em.query(
                "select r from BalanceRow r${c.where()} order by r.invoiceId $direction",
                BalanceRow::class.java,
                *c.values.toTypedArray(),
                limit = limit + 1,
            )
        return Page(rows.take(limit).map(::toDomain), rows.size > limit)
    }

    override fun count(filter: BalanceFilter): Long {
        val c = conditions(filter)
        return em.query("select count(r) from BalanceRow r${c.where()}", Long::class.javaObjectType, *c.values.toTypedArray()).single()
    }

    override fun add(balance: PaymentBalance) {
        em.persist(
            BalanceRow(
                balance.invoiceId,
                balance.sellerId,
                balance.invoiceNumber,
                balance.currency,
                balance.grandTotal,
                balance.paidAmount,
                balance.state,
                balance.version,
                balance.createdAt,
                balance.updatedAt,
                balance.creditedTotal,
            ),
        )
    }

    // The managed row was read in this unit of work: its lock version is checked when the change is written, so a change
    // that another request made in between is a lost race, not an overwrite (X1).
    override fun save(balance: PaymentBalance) {
        val row = em.find(BalanceRow::class.java, balance.invoiceId) ?: throw ConcurrencyConflictException()
        row.paidAmount = balance.paidAmount
        row.creditedTotal = balance.creditedTotal
        row.state = balance.state
        row.version = balance.version
        row.updatedAt = balance.updatedAt
    }

    private fun conditions(filter: BalanceFilter): Conditions {
        val c = Conditions()
        c.add("r.invoiceId = :invoice", "invoice", filter.invoiceId)
        c.add("r.state = :state", "state", filter.state)
        return c
    }

    private fun toDomain(r: BalanceRow) =
        PaymentBalance.restore(
            r.invoiceId,
            r.sellerId,
            r.invoiceNumber,
            r.currency,
            r.grandTotal,
            r.paidAmount,
            r.state,
            r.version,
            r.createdAt,
            r.updatedAt,
            r.creditedTotal,
        )
}
