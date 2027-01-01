package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.payments.contracts.PaymentBalanceInfo
import com.eolentislabs.eolent.payments.contracts.PaymentBalanceLookup
import com.eolentislabs.eolent.payments.contracts.PaymentInfo
import com.eolentislabs.eolent.payments.contracts.PaymentLookup
import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import java.util.UUID

/** What the module offers other modules about records (PRD K1), over the store of the current tenant. Records are never deleted. */
public class PaymentLookups(
    private val store: PaymentStore,
) : PaymentLookup {
    override fun get(id: UUID): PaymentInfo? = store.find(id)?.let(::info)

    override fun listByInvoice(invoiceId: UUID): List<PaymentInfo> = store.listByInvoice(invoiceId).map(::info)

    private fun info(p: Payment) =
        PaymentInfo(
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
            p.recordedAtConfirmation,
            p.recordedAt,
        )
}

/** What the module offers other modules about balances (PRD K1, B3). An invoice that has no balance yet (P6) has none to return. */
public class PaymentBalanceLookups(
    private val store: PaymentBalanceStore,
) : PaymentBalanceLookup {
    override fun get(invoiceId: UUID): PaymentBalanceInfo? = store.find(invoiceId)?.let(::info)

    override fun getMany(invoiceIds: Collection<UUID>): List<PaymentBalanceInfo> =
        if (invoiceIds.isEmpty()) emptyList() else store.findMany(invoiceIds.toSet()).map(::info)

    private fun info(b: PaymentBalance) =
        PaymentBalanceInfo(
            b.invoiceId,
            b.sellerId,
            b.invoiceNumber,
            b.currency,
            b.grandTotal,
            b.paidAmount,
            b.outstanding,
            b.state,
            b.version,
            b.updatedAt,
            b.creditedTotal,
            b.amountDue,
        )
}
