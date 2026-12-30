package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.data.EolentUnitOfWorkAutoConfiguration
import com.eolentislabs.eolent.data.ModuleSchema
import com.eolentislabs.eolent.invoicing.contracts.InvoiceLookup
import com.eolentislabs.eolent.invoicing.contracts.InvoicePaymentState
import com.eolentislabs.eolent.invoicing.contracts.SellerLookup
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.settings.Settings
import com.eolentislabs.eolent.payments.application.CreditNoteConfirmedSubscriber
import com.eolentislabs.eolent.payments.application.InvoiceConfirmedSubscriber
import com.eolentislabs.eolent.payments.application.InvoicePaymentStateSubscriber
import com.eolentislabs.eolent.payments.application.PaymentBalanceLookups
import com.eolentislabs.eolent.payments.application.PaymentLookups
import com.eolentislabs.eolent.payments.application.PaymentService
import com.eolentislabs.eolent.payments.contracts.PaymentBalanceLookup
import com.eolentislabs.eolent.payments.contracts.PaymentLookup
import com.eolentislabs.eolent.payments.infrastructure.PaymentsStores
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.type.AnnotationMetadata
import java.time.Clock

/** Lets Hibernate find the module's rows next to the application's own entities. */
internal class PaymentsEntityPackages : ImportBeanDefinitionRegistrar {
    override fun registerBeanDefinitions(
        importingClassMetadata: AnnotationMetadata,
        registry: BeanDefinitionRegistry,
    ) {
        AutoConfigurationPackages.register(registry, "com.eolentislabs.eolent.payments.infrastructure")
    }
}

/**
 * The Payments module: its tables (`db/eolent-modules/payments`), the stores, the use cases, the subscribers of the outbox
 * (the confirmation of an invoice, and the paid state told to Invoicing), the lookups other modules use (`PaymentLookup`,
 * `PaymentBalanceLookup`) and the operations. Add it after Invoicing, and grant the write of the payment state to it with
 * `eolent.invoicing.accepts-payment-state=true`.
 */
@AutoConfiguration(after = [EolentUnitOfWorkAutoConfiguration::class])
@Import(PaymentsEntityPackages::class, PaymentsController::class)
public class PaymentsAutoConfiguration {
    @Bean
    public fun eolentPaymentsSchema(): ModuleSchema = ModuleSchema("payments")

    @Bean
    @ConditionalOnMissingBean
    public fun eolentPaymentsStores(em: EntityManager): PaymentsStores = PaymentsStores(em)

    @Bean
    @ConditionalOnMissingBean
    @Suppress("LongParameterList") // The collaborators of the use cases, wired by name.
    public fun eolentPaymentService(
        stores: PaymentsStores,
        invoices: InvoiceLookup,
        sellers: SellerLookup,
        settings: Settings,
        unit: UnitOfWork,
        ids: IdGenerator,
        clock: ObjectProvider<Clock>,
        audit: ObjectProvider<AuditTrail>,
    ): PaymentService =
        PaymentService(
            stores.payments,
            stores.balances,
            invoices,
            sellers,
            settings,
            unit,
            ids,
            clock.getIfAvailable { Clock.systemUTC() },
            audit.ifAvailable,
        )

    /** P6 and P7: the confirmation of an invoice. The outbox delivers it at least once. */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentInvoiceConfirmedSubscriber(service: PaymentService): InvoiceConfirmedSubscriber = InvoiceConfirmedSubscriber(service)

    /** B4: the confirmation of a credit note. */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentCreditNoteConfirmedSubscriber(service: PaymentService): CreditNoteConfirmedSubscriber =
        CreditNoteConfirmedSubscriber(service)

    /** B2: telling Invoicing the paid state after every change of a balance. */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentInvoicePaymentStateSubscriber(target: ObjectProvider<InvoicePaymentState>): InvoicePaymentStateSubscriber =
        InvoicePaymentStateSubscriber { target.ifAvailable }

    // What other modules use (PRD K1), by the interfaces of the contracts.
    @Bean
    @ConditionalOnMissingBean(PaymentLookup::class)
    public fun eolentPaymentLookup(stores: PaymentsStores): PaymentLookup = PaymentLookups(stores.payments)

    @Bean
    @ConditionalOnMissingBean(PaymentBalanceLookup::class)
    public fun eolentPaymentBalanceLookup(stores: PaymentsStores): PaymentBalanceLookup = PaymentBalanceLookups(stores.balances)
}
