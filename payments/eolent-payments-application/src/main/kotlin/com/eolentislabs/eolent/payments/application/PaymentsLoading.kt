package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.invoicing.contracts.InvoiceInfo
import com.eolentislabs.eolent.invoicing.contracts.InvoiceLookup
import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentState
import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentStates
import com.eolentislabs.eolent.invoicing.contracts.InvoicingMigration
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.loading.LoadScope
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.payments.domain.BalanceStates
import com.eolentislabs.eolent.payments.domain.MoneyRules
import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import com.eolentislabs.eolent.payments.domain.PaymentChannels
import com.eolentislabs.eolent.payments.domain.PaymentKinds
import com.eolentislabs.eolent.payments.domain.PaymentMethods
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * A payment of an old system, against a loaded invoice. A row of its payments carries [amount] and its date: [paidOn] (a
 * date) or [paidAt] (a moment). An old system that holds only that an invoice was paid is loaded with [paidOnly]: one
 * payment of what is open on the invoice, with the paid date, or the due date when it holds none. A negative amount is
 * money given back: it is loaded as a refund of a payment of the invoice, the one [originalPaymentId] names, or else the
 * latest one before it that has that much left.
 */
public data class LoadPayment(
    val invoiceId: UUID?,
    val amount: BigDecimal? = null,
    val paidOn: LocalDate? = null,
    val paidAt: Instant? = null,
    val paidOnly: Boolean? = null,
    val method: String? = null,
    val channel: String? = null,
    val accountingAmount: BigDecimal? = null,
    val receiptNumber: String? = null,
    val note: String? = null,
    val originalPaymentId: UUID? = null,
)

// What a load of one payment wrote.
private data class Written(
    val payment: Payment,
    val balance: PaymentBalance,
    val replaced: Boolean,
)

/** Records a mark on the record a load is writing. */
public typealias PaymentMarker = (code: String, field: String) -> Unit

/**
 * The loading operation of the module (hub spec/load.md section 5): an old payment becomes a payment, the balance of its
 * invoice and the payment state in Invoicing, because a load publishes no events. A paid state never comes without a
 * payment. It runs only inside a load.
 */
@Suppress("LongParameterList") // The collaborators of the module: stores, the ports of Invoicing, the kernel's ports.
public class PaymentsLoading(
    private val store: PaymentStore,
    private val balances: PaymentBalanceStore,
    private val invoices: InvoiceLookup,
    private val state: InvoicePaymentState,
    private val migration: InvoicingMigration,
    private val ids: IdGenerator,
    private val unit: UnitOfWork,
    private val clock: Clock,
) {
    /** Loads a payment. */
    public fun create(
        request: LoadPayment,
        mark: PaymentMarker,
        leaveOut: (String) -> Nothing,
    ): UUID {
        requireLoad()
        val (payment, balance, replaced) = unit.run { write(request, leaveOut) }
        tell(balance)
        if (payment.kind == PaymentKinds.REFUND && request.originalPaymentId == null) mark("Payments.Legacy.RefundOfPayment", "amount")
        if (replaced) mark("Payments.Legacy.PaidOnlyReplaced", "amount")
        if (request.paidOnly == true) mark("Payments.Legacy.PaidWithoutPayment", "amount")
        if (request.paidAt == null && request.paidOn == null) mark("Payments.Legacy.PaidDateUnknown", "paidAt")
        return payment.id
    }

    /**
     * After the payments: every loaded invoice that none of them is for gets the balance an invoice confirmed in the
     * application has from its confirmation, and is unpaid from then on. Invoices of an old system that says nothing
     * about payments are not asked about. It does nothing a second time.
     */
    public fun openBalances() {
        requireLoad()
        var after: UUID? = null
        do {
            val page = migration.listAwaitingPaymentState(PAGE, after)
            for (invoiceId in page) {
                after = invoiceId
                val invoice = checkNotNull(invoices.get(invoiceId)) { "A loaded invoice is not found." }
                // An invoice below zero asks for no money; its state stays unknown, because "paid" would claim a payment.
                if (invoice.grandTotal.signum() >= 0) tell(unit.run { balances.findForUpdate(invoiceId) ?: open(invoice) })
            }
        } while (page.size == PAGE)
    }

    private fun open(invoice: InvoiceInfo): PaymentBalance =
        PaymentBalance
            .open(
                invoice.id,
                invoice.sellerId,
                invoice.documentNumber,
                invoice.currency,
                invoice.grandTotal,
                BigDecimal.ZERO,
                clock.instant().micros(),
                invoice.creditedTotal,
            ).also { balances.add(it) }

    private fun tell(balance: PaymentBalance) {
        val told = if (balance.state == BalanceStates.OVERPAID) InvoicePaymentStates.PAID else balance.state
        state.update(balance.invoiceId, told, balance.paidAmount.max(BigDecimal.ZERO), balance.version)
    }

    private fun write(
        request: LoadPayment,
        leaveOut: (String) -> Nothing,
    ): Written {
        val invoiceId = request.invoiceId ?: Refusals.refuse("Eolent.Validation.Required", "invoiceId")
        val invoice = invoices.get(invoiceId) ?: Refusals.refuse(PaymentErrors.INVOICE_NOT_CONFIRMED, "invoiceId")
        val balance = balances.findForUpdate(invoiceId)
        val refund = request.paidOnly != true && request.amount != null && request.amount.signum() < 0
        val amount = amountOf(request, invoice, balance, leaveOut)
        val method = methodOf(request, invoice)
        val channel = channelOf(request, method)
        val note = noteOf(request)
        texts(note, request.receiptNumber)
        // Noon keeps the day what it is in every time zone of Europe and America.
        val paidAt = (request.paidAt ?: (request.paidOn ?: invoice.dueDate).atTime(NOON, 0).toInstant(ZoneOffset.UTC)).micros()
        val (original, sequence) = if (refund) originalOf(invoiceId, request.originalPaymentId, amount, paidAt) else null to null
        val accounting = request.accountingAmount?.abs() ?: Payment.accountingAmountFor(amount, invoice.conversionRate)
        val now = clock.instant().micros()
        val payment =
            Payment(
                id = ids.next(),
                sellerId = invoice.sellerId,
                invoiceId = invoiceId,
                invoiceNumber = invoice.documentNumber,
                kind = if (refund) PaymentKinds.REFUND else PaymentKinds.PAYMENT,
                originalPaymentId = original?.id,
                sequence = sequence,
                method = method,
                channel = channel,
                paidAt = paidAt,
                amount = if (refund) amount.negate() else amount,
                currency = invoice.currency,
                accountingAmount = if (refund) accounting.negate() else accounting,
                accountingCurrency = invoice.accountingCurrency,
                locationCode = null,
                registerCode = null,
                receiptNumber = blank(request.receiptNumber),
                note = blank(note),
                recordedAtConfirmation = false,
                recordedBy = null,
                recordedAt = now,
            )
        store.add(payment)
        val replaced = !refund && replacesPaidOnly(request, balance, now)
        val changed = applied(payment, invoice, balance, now)
        store.flush()
        return Written(payment, changed, replaced)
    }

    private fun noteOf(request: LoadPayment): String? =
        if (request.paidOnly == true) "$PAID_ONLY_NOTE ${request.note.orEmpty()}".trim() else request.note

    // An invoice known only as paid was given one payment for that. When the old system has a payment of it after all,
    // that one tells what was paid: the made one is reversed, or the money would be there twice.
    private fun replacesPaidOnly(
        request: LoadPayment,
        balance: PaymentBalance?,
        now: Instant,
    ): Boolean {
        // The first record of an invoice has nothing to take the place of, and nor has a row that says only "paid".
        if (balance == null || request.paidOnly == true) return false
        val invoiceId = balance.invoiceId
        val made =
            store
                .list(PAGE, null, true, PaymentFilter(invoiceId = invoiceId, kind = PaymentKinds.PAYMENT))
                .items
                // A reversed one is done with; one that money was given back of is left as it is.
                .firstOrNull { it.note?.startsWith(PAID_ONLY_NOTE) == true && store.listPointingAt(listOf(it.id)).isEmpty() }
                ?: return false
        store.add(
            made.copy(
                id = ids.next(),
                kind = PaymentKinds.REVERSAL,
                originalPaymentId = made.id,
                sequence = 1,
                amount = made.amount.negate(),
                accountingAmount = made.accountingAmount.negate(),
                receiptNumber = null,
                note = null,
                recordedAt = now,
            ),
        )
        balance.apply(made.amount.negate(), now)
        return true
    }

    private fun applied(
        payment: Payment,
        invoice: InvoiceInfo,
        balance: PaymentBalance?,
        now: Instant,
    ): PaymentBalance =
        if (balance == null) {
            PaymentBalance
                .open(
                    invoice.id,
                    invoice.sellerId,
                    invoice.documentNumber,
                    invoice.currency,
                    invoice.grandTotal,
                    payment.amount,
                    now,
                    invoice.creditedTotal,
                ).also { balances.add(it) }
        } else {
            balance.also {
                // A load publishes no events: a credit note loaded since the balance came into being is taken here.
                it.credit(invoice.creditedTotal, now)
                it.apply(payment.amount, now)
                balances.save(it)
            }
        }

    // The database holds the sign of a record and the two decimals of money.
    private fun amountOf(
        request: LoadPayment,
        invoice: InvoiceInfo,
        balance: PaymentBalance?,
        leaveOut: (String) -> Nothing,
    ): BigDecimal {
        val paidOnly = request.paidOnly == true
        val given = if (!paidOnly && request.amount != null) request.amount.abs() else request.amount
        val amount =
            given
                ?: if (paidOnly) {
                    invoice.grandTotal + invoice.creditedTotal - (balance?.paidAmount ?: BigDecimal.ZERO)
                } else {
                    Refusals.refuse("Eolent.Validation.Required", "amount")
                }
        if (paidOnly && request.amount == null && amount.signum() <= 0) leaveOut(NOTHING_OPEN)
        if (amount.signum() <= 0 || amount > MoneyRules.max || !MoneyRules.hasValidDecimals(amount)) {
            Refusals.refuse("Eolent.Validation.Invalid", "amount")
        }
        return amount
    }

    private fun methodOf(
        request: LoadPayment,
        invoice: InvoiceInfo,
    ): String {
        val method = request.method?.takeIf { it.isNotBlank() } ?: invoice.paymentMethod
        if (!PaymentMethods.isValid(method)) Refusals.refuse("Eolent.Validation.Invalid", "method")
        return method
    }

    private fun channelOf(
        request: LoadPayment,
        method: String,
    ): String {
        val atHand = method == PaymentMethods.CASH || method == PaymentMethods.CARD
        val channel = request.channel ?: if (atHand) PaymentChannels.IN_PERSON else PaymentChannels.REMOTE
        if (!PaymentChannels.isValid(channel)) Refusals.refuse("Eolent.Validation.Invalid", "channel")
        return channel
    }

    private fun texts(
        note: String?,
        receiptNumber: String?,
    ) {
        val violations = Violations()
        violations.tooLong("note", note, PaymentRules.MAX_NOTE_LENGTH)
        violations.tooLong("receiptNumber", receiptNumber, PaymentRules.MAX_CODE_LENGTH)
        violations.throwIfAny()
    }

    // The payment a refund of the old system gives back, and the number of the refund among what points at it (PRD P3):
    // the one the mapping names, or else the latest payment of the invoice not after the refund, then any, that has that
    // much left.
    private fun originalOf(
        invoiceId: UUID,
        named: UUID?,
        amount: BigDecimal,
        paidAt: Instant,
    ): Pair<Payment, Int> {
        val candidates =
            if (named != null) {
                listOfNotNull(store.find(named)?.takeIf { it.kind == PaymentKinds.PAYMENT && it.invoiceId == invoiceId })
            } else {
                store.list(PAGE, null, true, PaymentFilter(invoiceId = invoiceId, kind = PaymentKinds.PAYMENT)).items
            }
        val followUps = store.listPointingAt(candidates.map { it.id })
        val undone = store.listPointingAt(followUps.map { it.id })
        val reversed = (followUps + undone).filter { it.kind == PaymentKinds.REVERSAL }.mapNotNull { it.originalPaymentId }.toSet()
        for (candidate in candidates.sortedWith(compareByDescending<Payment> { it.paidAt <= paidAt }.thenByDescending { it.paidAt })) {
            val own = followUps.filter { it.originalPaymentId == candidate.id }
            val left = candidate.amount + own.filter { it.kind == PaymentKinds.REFUND && it.id !in reversed }.sumOf { it.amount }
            if (candidate.id !in reversed && amount <= left) return candidate to own.size + 1
        }
        Refusals.refuse("Payments.Legacy.RefundWithoutPayment", "amount")
    }

    private fun requireLoad() {
        check(LoadScope.isActive) { "A loading operation runs only inside a load (hub spec/load.md section 2)." }
    }

    private fun blank(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }

    public companion object {
        /** The rules a payment may be loaded against. */
        public val MARKS: List<String> =
            listOf(
                "Payments.Legacy.PaidWithoutPayment",
                "Payments.Legacy.PaidDateUnknown",
                "Payments.Legacy.RefundOfPayment",
                "Payments.Legacy.PaidOnlyReplaced",
            )

        /**
         * The code by which a row is left out: an invoice known only as paid that asks for nothing more, credited in full
         * or covered by its payments.
         */
        public const val NOTHING_OPEN: String = "Payments.Legacy.NothingOpen"

        // The note of the payment written for an invoice that was only known as paid, and how the load knows it again
        // when the old system has the payment itself later.
        private const val PAID_ONLY_NOTE = "Loaded from an old system that holds only that the invoice was paid."

        private const val PAGE = 200
        private const val NOON = 12
    }
}
