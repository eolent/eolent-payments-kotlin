package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.invoicing.contracts.InvoiceInfo
import com.eolentislabs.eolent.invoicing.contracts.InvoiceLookup
import com.eolentislabs.eolent.invoicing.contracts.SellerLookup
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.settings.Settings
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.payments.contracts.PaymentEvents
import com.eolentislabs.eolent.payments.domain.BalanceStates
import com.eolentislabs.eolent.payments.domain.MoneyRules
import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import com.eolentislabs.eolent.payments.domain.PaymentChannels
import com.eolentislabs.eolent.payments.domain.PaymentKinds
import com.eolentislabs.eolent.payments.domain.PaymentMethods
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A record with the refunds and the reversal that point at it (PRD A1). */
public data class PaymentDetail(
    val payment: Payment,
    /** The refunds of it, in the order they were made; empty for a record that cannot be refunded. */
    val refunds: List<Payment>,
    val reversal: Payment?,
)

/** The names of the settings of the module (PRD section 9). */
public object PaymentsSettings {
    /** The prefix of the channel defaults, one setting per method: `Payments.DefaultChannel.<Method>`. */
    public const val DEFAULT_CHANNEL_PREFIX: String = "Payments.DefaultChannel."
}

/**
 * The use cases of payments: record one (PRD R1 to R3, P1, H1), refund (P3) and reverse (P2) one, keep the balance of
 * an invoice (P4 to P6), list and read them (A1, B3).
 */
@Suppress("LongParameterList") // The collaborators of the module: stores, the lookups of Invoicing, the kernel's ports.
public class PaymentService(
    private val store: PaymentStore,
    private val balances: PaymentBalanceStore,
    private val invoices: InvoiceLookup,
    private val sellers: SellerLookup,
    private val settings: Settings,
    private val unit: UnitOfWork,
    private val ids: IdGenerator,
    private val clock: Clock,
    audit: AuditTrail? = null,
) {
    private val audit = PaymentsAudit(audit)

    /** Records a payment (PRD R1): money received, with or without an invoice. */
    public fun record(request: RecordPayment): Payment {
        request.validate()
        return PaymentTransactions.run(unit) { outbox ->
            val now = clock.instant().micros()
            val paidAt = checkedPaidAt(request.paidAt!!, now)
            val method = request.method!!
            val amount = request.amount!!
            val sellerId = request.sellerId!!
            val invoice = request.invoiceId?.let { invoiceFor(it, sellerId, request.currency!!) }
            val (accountingCurrency, accountingAmount) =
                if (invoice != null) {
                    invoice.accountingCurrency to Payment.accountingAmountFor(amount, invoice.conversionRate)
                } else {
                    accountingWithoutInvoice(sellerId, request)
                }
            val payment =
                Payment(
                    id = ids.next(),
                    sellerId = sellerId,
                    invoiceId = request.invoiceId,
                    invoiceNumber = invoice?.documentNumber,
                    kind = PaymentKinds.PAYMENT,
                    originalPaymentId = null,
                    sequence = null,
                    method = method,
                    channel = request.channel ?: defaultChannel(method) ?: Refusals.refuse(PaymentErrors.CHANNEL_REQUIRED, "channel"),
                    paidAt = paidAt,
                    amount = amount,
                    currency = request.currency!!,
                    accountingAmount = accountingAmount,
                    accountingCurrency = accountingCurrency,
                    locationCode = blank(request.locationCode),
                    registerCode = blank(request.registerCode),
                    receiptNumber = blank(request.receiptNumber),
                    note = blank(request.note),
                    recordedAtConfirmation = false,
                    recordedBy = TenantContext.currentCaller?.id,
                    recordedAt = now,
                )
            save(outbox, payment, invoice, now)
            payment
        }
    }

    // P1: a confirmed invoice of the same seller, in the same currency. The lookup never returns a draft.
    private fun invoiceFor(
        invoiceId: UUID,
        sellerId: UUID,
        currency: String,
    ): InvoiceInfo {
        val invoice = invoices.get(invoiceId) ?: Refusals.refuse(PaymentErrors.INVOICE_NOT_CONFIRMED, "invoiceId")
        if (invoice.sellerId != sellerId) Refusals.refuse(PaymentErrors.SELLER_MISMATCH, "sellerId")
        if (invoice.currency != currency) Refusals.refuse(PaymentErrors.CURRENCY_MISMATCH, "currency")
        return invoice
    }

    // R1: without an invoice the seller is an active seller of Invoicing. R3: in the accounting currency of the seller the
    // amounts are the same; in another one the caller states the accounting amount.
    private fun accountingWithoutInvoice(
        sellerId: UUID,
        request: RecordPayment,
    ): Pair<String, BigDecimal> {
        val seller = sellers.get(sellerId)
        if (seller == null) Refusals.refuse(PaymentErrors.SELLER_NOT_FOUND, "sellerId")
        if (!seller.isActive) Refusals.refuse(PaymentErrors.SELLER_NOT_ACTIVE, "sellerId")
        val amount =
            if (request.currency == seller.accountingCurrency) {
                request.amount!!
            } else {
                request.accountingAmount ?: Refusals.refuse(PaymentErrors.ACCOUNTING_AMOUNT_REQUIRED, "accountingAmount")
            }
        return seller.accountingCurrency to amount
    }

    /**
     * Gives back part or all of a payment (PRD P3): at most the payment's amount minus its refunds that are not reversed.
     * The refund has its own method, channel and `paidAt`, and the payment's currency, invoice and seller. The record is
     * saved with the next sequence of the payment, which the database holds unique, so two refunds made at the same time
     * cannot together give back more than was paid (X1).
     */
    public fun refund(
        paymentId: UUID,
        request: RefundPayment,
    ): Payment {
        request.validate()
        return PaymentTransactions.run(unit) { outbox ->
            val now = clock.instant().micros()
            val paidAt = checkedPaidAt(request.paidAt!!, now)
            val original = getRequired(paymentId)
            if (original.kind != PaymentKinds.PAYMENT) Refusals.refuseParameter(PaymentErrors.REFUND_OF_NON_PAYMENT, "paymentId")
            val followUps = store.listPointingAt(listOf(original.id))
            if (followUps.any { it.kind == PaymentKinds.REVERSAL }) Refusals.refuseParameter(PaymentErrors.PAYMENT_REVERSED, "paymentId")
            val refundable = original.amount + liveRefunds(followUps).sumOf { it.amount }
            val amount = request.amount!!
            if (amount > refundable) Refusals.refuse(PaymentErrors.REFUND_EXCEEDS_PAYMENT, "amount")
            val invoice = original.invoiceId?.let { invoices.get(it) }
            val method = request.method!!
            val refund =
                Payment(
                    id = ids.next(),
                    sellerId = original.sellerId,
                    invoiceId = original.invoiceId,
                    invoiceNumber = original.invoiceNumber,
                    kind = PaymentKinds.REFUND,
                    originalPaymentId = original.id,
                    sequence = followUps.size + 1,
                    method = method,
                    channel = request.channel ?: defaultChannel(method) ?: Refusals.refuse(PaymentErrors.CHANNEL_REQUIRED, "channel"),
                    paidAt = paidAt,
                    amount = amount.negate(),
                    currency = original.currency,
                    accountingAmount = refundAccounting(original, invoice, amount),
                    accountingCurrency = original.accountingCurrency,
                    locationCode = blank(request.locationCode),
                    registerCode = blank(request.registerCode),
                    receiptNumber = blank(request.receiptNumber),
                    note = blank(request.note),
                    recordedAtConfirmation = false,
                    recordedBy = TenantContext.currentCaller?.id,
                    recordedAt = now,
                )
            save(outbox, refund, invoice, now)
            refund
        }
    }

    private fun refundAccounting(
        original: Payment,
        invoice: InvoiceInfo?,
        amount: BigDecimal,
    ): BigDecimal =
        when {
            invoice != null -> Payment.accountingAmountFor(amount, invoice.conversionRate).negate()

            original.currency == original.accountingCurrency -> amount.negate()

            // No invoice and a foreign currency: the part of the payment's accounting amount that this refund is of the payment.
            else -> proportionalAccounting(original, amount).negate()
        }

    private fun proportionalAccounting(
        original: Payment,
        amount: BigDecimal,
    ): BigDecimal =
        MoneyRules.round(original.accountingAmount.multiply(amount).divide(original.amount, PRECISION_DECIMALS, RoundingMode.HALF_UP))

    /**
     * Cancels a record made by mistake with a reversal of its full amount (PRD P2). The reversal takes the original's
     * method, channel, location and register and has its own `paidAt`. It targets a payment or a refund, never a reversal;
     * a record is reversed at most once (the database holds it unique); a payment whose refunds are not all reversed
     * cannot be reversed.
     */
    public fun reverse(
        paymentId: UUID,
        request: ReversePayment,
    ): Payment {
        request.validate()
        return PaymentTransactions.run(unit) { outbox ->
            val now = clock.instant().micros()
            val paidAt = checkedPaidAt(request.paidAt!!, now)
            val original = getRequired(paymentId)
            if (original.kind == PaymentKinds.REVERSAL) Refusals.refuseParameter(PaymentErrors.REVERSAL_OF_REVERSAL, "paymentId")
            val followUps = store.listPointingAt(listOf(original.id))
            if (followUps.any { it.kind == PaymentKinds.REVERSAL }) Refusals.refuseParameter(PaymentErrors.ALREADY_REVERSED, "paymentId")
            if (liveRefunds(followUps).isNotEmpty()) Refusals.refuseParameter(PaymentErrors.HAS_REFUNDS, "paymentId")
            val reversal =
                Payment(
                    id = ids.next(),
                    sellerId = original.sellerId,
                    invoiceId = original.invoiceId,
                    invoiceNumber = original.invoiceNumber,
                    kind = PaymentKinds.REVERSAL,
                    originalPaymentId = original.id,
                    sequence = followUps.size + 1,
                    method = original.method,
                    channel = original.channel,
                    paidAt = paidAt,
                    amount = original.amount.negate(),
                    currency = original.currency,
                    accountingAmount = original.accountingAmount.negate(),
                    accountingCurrency = original.accountingCurrency,
                    locationCode = original.locationCode,
                    registerCode = original.registerCode,
                    receiptNumber = null,
                    note = blank(request.note),
                    recordedAtConfirmation = false,
                    recordedBy = TenantContext.currentCaller?.id,
                    recordedAt = now,
                )
            save(outbox, reversal, null, now)
            reversal
        }
    }

    /**
     * Handles the confirmation of an invoice (PRD P6, P7, B2): the balance comes into being at version 1, and an invoice
     * confirmed `paidAtConfirmation` with a grand total above zero gets its one record of the grand total, with the method
     * of the invoice, channel `inPerson` and `paidAt` the confirmation time. Delivery is at least once: a repeat records
     * nothing more, also after the record was reversed (the database holds it unique).
     */
    public fun handleInvoiceConfirmed(
        invoiceId: UUID,
        confirmedAt: Instant,
    ) {
        PaymentTransactions.run(unit) { outbox ->
            val invoice =
                invoices.get(invoiceId)
                    ?: error("The confirmed invoice $invoiceId is not visible yet; the event is delivered again.")
            val now = clock.instant().micros()
            if (invoice.paidAtConfirmation && invoice.grandTotal.signum() > 0 && !store.hasConfirmationRecord(invoiceId)) {
                check(PaymentMethods.isValid(invoice.paymentMethod)) {
                    "The invoice $invoiceId is paid at confirmation with the unknown method '${invoice.paymentMethod}'."
                }
                save(outbox, confirmationRecord(invoice, confirmedAt, now), invoice, now)
            } else if (balances.findForUpdate(invoiceId) == null) {
                val balance =
                    PaymentBalance.open(
                        invoiceId,
                        invoice.sellerId,
                        invoice.documentNumber,
                        invoice.currency,
                        invoice.grandTotal,
                        BigDecimal.ZERO,
                        now,
                        invoice.creditedTotal,
                    )
                balances.add(balance)
                afterBalanceChanged(outbox, balance, null, null)
            }
        }
    }

    /**
     * Handles the confirmation of a credit note (PRD B4): the balance of the corrected invoice, if it has one, takes the
     * invoice's credited total. It is read while the balance is held for the change, so that repeats and any order of
     * delivery give the same result. A credit note creates no balance and is not a payment.
     */
    public fun handleCreditNoteConfirmed(invoiceId: UUID) {
        PaymentTransactions.run(unit) { outbox ->
            val balance = balances.findForUpdate(invoiceId) ?: return@run
            val invoice =
                invoices.get(invoiceId) ?: error("The credited invoice $invoiceId is not visible yet; the event is delivered again.")
            val previous = balance.state
            if (balance.credit(invoice.creditedTotal, clock.instant().micros())) {
                balances.save(balance)
                afterBalanceChanged(outbox, balance, previous, null)
            }
        }
    }

    private fun confirmationRecord(
        invoice: InvoiceInfo,
        confirmedAt: Instant,
        now: Instant,
    ) = Payment(
        id = ids.next(),
        sellerId = invoice.sellerId,
        invoiceId = invoice.id,
        invoiceNumber = invoice.documentNumber,
        kind = PaymentKinds.PAYMENT,
        originalPaymentId = null,
        sequence = null,
        method = invoice.paymentMethod,
        channel = PaymentChannels.IN_PERSON,
        paidAt = confirmedAt.micros(),
        amount = invoice.grandTotal,
        currency = invoice.currency,
        accountingAmount = invoice.grandTotalAccounting,
        accountingCurrency = invoice.accountingCurrency,
        locationCode = null,
        registerCode = null,
        receiptNumber = null,
        note = null,
        recordedAtConfirmation = true,
        recordedBy = null,
        recordedAt = now,
    )

    // The refunds among the records that point at a payment, less those that a reversal cancelled.
    private fun liveRefunds(followUps: List<Payment>): List<Payment> {
        val refunds = followUps.filter { it.kind == PaymentKinds.REFUND }
        if (refunds.isEmpty()) return refunds
        val reversed =
            store
                .listPointingAt(refunds.map { it.id })
                .filter { it.kind == PaymentKinds.REVERSAL }
                .mapNotNull { it.originalPaymentId }
                .toSet()
        return refunds.filter { it.id !in reversed }
    }

    // Adds the record, publishes its event (P8) and moves the balance of its invoice, all in the unit of work of the record.
    private fun save(
        outbox: Outbox,
        record: Payment,
        invoice: InvoiceInfo?,
        now: Instant,
    ) {
        store.add(record)
        audit.created(outbox, "Payment", record.id, snapshot(record))
        val type =
            when (record.kind) {
                PaymentKinds.REFUND -> PaymentEvents.REFUNDED
                PaymentKinds.REVERSAL -> PaymentEvents.REVERSED
                else -> PaymentEvents.RECEIVED
            }
        outbox.publish(type, PaymentEventData.record(record), record.id.toString())
        applyToBalance(outbox, record, invoice, now)
        // The unique indexes (a record's place among those of its original, the one record made at confirmation) are checked
        // here, so a lost race is raised inside the transaction that retries it.
        store.flush()
    }

    private fun snapshot(p: Payment) =
        PaymentsAudit.node(
            "sellerId" to p.sellerId,
            "invoiceId" to p.invoiceId,
            "kind" to p.kind,
            "originalPaymentId" to p.originalPaymentId,
            "method" to p.method,
            "channel" to p.channel,
            "paidAt" to p.paidAt,
            "amount" to p.amount,
            "currency" to p.currency,
            "accountingAmount" to p.accountingAmount,
            "note" to p.note,
        )

    /**
     * Moves the balance of the record's invoice by its signed amount (PRD P4 to P6, B1). The first record of an invoice
     * opens the balance at version 1; every later one adds one to the version. The balance is saved against the row it was
     * read at, so records of one invoice that arrive together cannot both apply to the same version (X1).
     */
    private fun applyToBalance(
        outbox: Outbox,
        record: Payment,
        invoice: InvoiceInfo?,
        now: Instant,
    ) {
        val invoiceId = record.invoiceId ?: return
        val balance = balances.findForUpdate(invoiceId)
        if (balance == null) {
            val info = invoice ?: invoices.get(invoiceId) ?: Refusals.refuse(PaymentErrors.INVOICE_NOT_CONFIRMED, "invoiceId")
            val opened =
                PaymentBalance.open(
                    invoiceId,
                    record.sellerId,
                    info.documentNumber,
                    info.currency,
                    info.grandTotal,
                    record.amount,
                    now,
                    info.creditedTotal,
                )
            balances.add(opened)
            afterBalanceChanged(outbox, opened, null, record)
        } else {
            val previous = balance.state
            balance.apply(record.amount, now)
            balances.save(balance)
            afterBalanceChanged(outbox, balance, previous, record)
        }
    }

    /**
     * A balance has changed: publishes `payments.invoice.balance-changed` for every change, also when the state stays the
     * same, and `payments.invoice.paid` when the state enters `paid` or `overpaid` from another one (PRD B1). Telling
     * Invoicing the paid state (B2) follows the balance event, after the commit, so it can be retried without touching the record.
     */
    private fun afterBalanceChanged(
        outbox: Outbox,
        balance: PaymentBalance,
        previousState: String?,
        record: Payment?,
    ) {
        val subject = balance.invoiceId.toString()
        outbox.publish(PaymentEvents.BALANCE_CHANGED, PaymentEventData.balanceChanged(balance), subject)
        // A credit note can settle an invoice: no record moved the balance then, and the event names none.
        if (isPaid(balance.state) && !isPaid(previousState)) {
            outbox.publish(PaymentEvents.INVOICE_PAID, PaymentEventData.invoicePaid(balance, record), subject)
        }
    }

    // R2: any offset is accepted, the time is kept in UTC, and it is never more than five minutes in the future.
    private fun checkedPaidAt(
        paidAt: Instant,
        now: Instant,
    ): Instant {
        val at = paidAt.micros()
        if (at > now + FUTURE_TOLERANCE) Refusals.refuse(PaymentErrors.PAID_AT_IN_FUTURE, "paidAt")
        return at
    }

    /**
     * The channel a method has when a request names none (PRD H1, H2): the tenant's setting `Payments.DefaultChannel.<Method>`.
     * Any value that is not a channel, `none` included, is no default, because the settings contract checks only the type of
     * a value and a mistyped one is never recorded as a channel.
     */
    public fun defaultChannel(method: String): String? {
        val value = settings.string(PaymentsSettings.DEFAULT_CHANNEL_PREFIX + PaymentMethods.settingSuffix(method))
        return value.takeIf { PaymentChannels.isValid(it) }
    }

    /** One payment; not found when there is none. */
    public fun getRequired(id: UUID): Payment = store.find(id) ?: notFound()

    /** One record with the refunds and the reversal that point at it (PRD A1). */
    public fun getDetail(id: UUID): PaymentDetail {
        val payment = getRequired(id)
        val followUps = store.listPointingAt(listOf(id))
        return PaymentDetail(
            payment,
            followUps.filter { it.kind == PaymentKinds.REFUND },
            followUps.firstOrNull {
                it.kind ==
                    PaymentKinds.REVERSAL
            },
        )
    }

    /** The balance of an invoice (PRD B3); not found when it has none, which is an invoice that has no record yet (P6). */
    public fun getBalanceRequired(invoiceId: UUID): PaymentBalance = balances.find(invoiceId) ?: notFound()

    public fun listBalances(
        limit: Int,
        after: UUID?,
        descending: Boolean,
        filter: BalanceFilter,
    ): Page<PaymentBalance> = balances.list(limit, after, descending, filter)

    public fun countBalances(filter: BalanceFilter): Long = balances.count(filter)

    public fun list(
        limit: Int,
        after: PaymentPosition?,
        descending: Boolean,
        filter: PaymentFilter,
    ): Page<Payment> = store.list(limit, after, descending, filter)

    public fun count(filter: PaymentFilter): Long = store.count(filter)

    public companion object {
        /** How far in the future `paidAt` may be (PRD R2). */
        public val FUTURE_TOLERANCE: Duration = Duration.ofMinutes(5)

        // The quotient is carried to more places than the two it is rounded to.
        private const val PRECISION_DECIMALS = 8
    }
}

/** The error codes of recording a payment; each has a message in `i18n/en.json`. */
public object PaymentErrors {
    /** The invoice does not exist, or is a draft (P1). */
    public const val INVOICE_NOT_CONFIRMED: String = "Payments.Payment.InvoiceNotConfirmed"

    /** The seller is not the seller of the invoice (P1). */
    public const val SELLER_MISMATCH: String = "Payments.Payment.SellerMismatch"

    /** The currency is not the invoice's (P1). */
    public const val CURRENCY_MISMATCH: String = "Payments.Payment.CurrencyMismatch"

    /** The seller does not exist (R1). */
    public const val SELLER_NOT_FOUND: String = "Payments.Payment.SellerNotFound"

    /** The seller is deactivated (R1). */
    public const val SELLER_NOT_ACTIVE: String = "Payments.Payment.SellerNotActive"

    /** A payment without an invoice in another currency than the accounting currency needs its accounting amount (R3). */
    public const val ACCOUNTING_AMOUNT_REQUIRED: String = "Payments.Payment.AccountingAmountRequired"

    /** The request names no channel and the method has no default (H1). */
    public const val CHANNEL_REQUIRED: String = "Payments.Payment.ChannelRequired"

    /** `paidAt` is more than five minutes in the future (R2). */
    public const val PAID_AT_IN_FUTURE: String = "Payments.Payment.PaidAtInFuture"

    /** Only a payment is refunded; a refund or a reversal is not (P3). */
    public const val REFUND_OF_NON_PAYMENT: String = "Payments.Payment.RefundOfNonPayment"

    /** A reversed payment cannot be refunded (P3). */
    public const val PAYMENT_REVERSED: String = "Payments.Payment.PaymentReversed"

    /** The amount is more than the payment minus its refunds that are not reversed (P3). */
    public const val REFUND_EXCEEDS_PAYMENT: String = "Payments.Payment.RefundExceedsPayment"

    /** A reversal is not reversed (P2). */
    public const val REVERSAL_OF_REVERSAL: String = "Payments.Payment.ReversalOfReversal"

    /** A record is reversed at most once (P2). */
    public const val ALREADY_REVERSED: String = "Payments.Payment.AlreadyReversed"

    /** A payment that has refunds which are not reversed cannot be reversed (P2). */
    public const val HAS_REFUNDS: String = "Payments.Payment.HasRefunds"
}

private fun isPaid(state: String?): Boolean = state == BalanceStates.PAID || state == BalanceStates.OVERPAID

private fun blank(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }
