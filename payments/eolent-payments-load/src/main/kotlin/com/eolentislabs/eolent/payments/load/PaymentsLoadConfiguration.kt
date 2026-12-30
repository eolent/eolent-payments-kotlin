package com.eolentislabs.eolent.payments.load

import com.eolentislabs.eolent.invoicing.contracts.InvoiceLookup
import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentState
import com.eolentislabs.eolent.invoicing.contracts.InvoicingMigration
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.load.LoadWriter
import com.eolentislabs.eolent.payments.application.LoadPayment
import com.eolentislabs.eolent.payments.application.PaymentsLoading
import com.eolentislabs.eolent.payments.infrastructure.PaymentsRecordTypes
import com.eolentislabs.eolent.payments.infrastructure.PaymentsStores
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * How the payments of an old system are written, for a load program that has the Payments module: add it to
 * `LoadProgram.application(...)` beside the load configurations of Parties and Invoicing, and grant the write of the
 * payment state (`eolent.invoicing.accepts-payment-state=true`). In a mapping the entry of the old payments stands before
 * the entry of the invoices that are only known as paid, and the entry of the negative ones (money given back) after both.
 */
@Configuration(proxyBeanMethods = false)
public class PaymentsLoadConfiguration {
    @Bean
    @Suppress("LongParameterList") // The collaborators of the loading operation, wired by name.
    public fun eolentPaymentsLoading(
        stores: PaymentsStores,
        invoices: InvoiceLookup,
        state: InvoicePaymentState,
        migration: InvoicingMigration,
        ids: IdGenerator,
        unit: UnitOfWork,
        clock: ObjectProvider<Clock>,
    ): PaymentsLoading =
        PaymentsLoading(stores.payments, stores.balances, invoices, state, migration, ids, unit, clock.getIfAvailable { Clock.systemUTC() })

    @Bean
    public fun eolentPaymentsPaymentLoadWriter(loading: PaymentsLoading): LoadWriter<LoadPayment> =
        LoadWriter(
            "payments",
            "Payment",
            PaymentsRecordTypes.payment,
            LoadPayment::class,
            create = { request, record ->
                loading.create(request, { code, field -> record.mark(code, field) }, record::leaveOut)
            },
            rebuild = loading::openBalances,
            mayMark = PaymentsLoading.MARKS,
            mayLeaveOut = listOf(PaymentsLoading.NOTHING_OPEN),
        )
}
