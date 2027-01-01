package com.eolentislabs.eolent.payments.infrastructure

import kotlin.reflect.KClass

/** The JPA classes of the records a load writes: the load reads what it wrote by them. */
public object PaymentsRecordTypes {
    public val payment: KClass<*> = PaymentRow::class
}
