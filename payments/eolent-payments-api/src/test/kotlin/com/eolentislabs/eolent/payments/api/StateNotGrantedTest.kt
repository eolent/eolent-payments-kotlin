package com.eolentislabs.eolent.payments.api

import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** B2 when the host has not granted Invoicing's payment state write: the payment is kept and the delivery waits and is retried. */
@SpringBootTest(
    classes = [PaymentsHost::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["eolent.invoicing.accepts-payment-state=false"],
)
@AutoConfigureRestTestClient
class StateNotGrantedTest : PaymentsTest() {
    @Test
    @Trait("requirement", "B2")
    fun `without the grant the payment is recorded, Invoicing shows no state and the delivery is retried`() {
        val invoice = f.invoiceWithBalance()
        val paid = f.pay(invoice, "21.00")
        assertEquals(201, paid.status)
        f.deliver()
        assertNull(admin.get("/api/v1/invoices/${invoice.id()}").body["paymentState"], "Invoicing was not told")
        assertEquals(200, admin.get("/api/v1/payments/${paid.id()}").status, "the record is kept")
        val waiting =
            jdbc.queryForList(
                "select attempts, delivered_at, last_error from eolent_outbox " +
                    "where type = 'payments.invoice.balance-changed' and json like ?",
                "%${invoice.id()}%",
            )
        assertTrue(waiting.isNotEmpty())
        assertTrue(waiting.all { it["delivered_at"] == null }, "the event is not delivered")
        assertTrue(waiting.any { (it["attempts"] as Number).toInt() > 0 }, "the delivery was tried")
        assertNotNull(waiting.firstNotNullOfOrNull { it["last_error"] }, "the reason is kept")
    }
}
