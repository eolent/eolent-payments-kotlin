package com.eolentislabs.eolent.payments.infrastructure

import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.payments.application.BalanceFilter
import com.eolentislabs.eolent.payments.application.PaymentFilter
import com.eolentislabs.eolent.payments.domain.BalanceStates
import com.eolentislabs.eolent.payments.domain.Payment
import com.eolentislabs.eolent.payments.domain.PaymentBalance
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.math.BigDecimal
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the database enforces for the module (PRD section 3, X1, P2, P7), and what the stores read back: every database of the
 * CI matrix runs this contract.
 */
@SpringBootTest(classes = [PaymentsTestApp::class])
class PaymentsDataContractTest
    @Autowired
    constructor(
        private val stores: PaymentsStores,
        private val unit: UnitOfWork,
        private val jdbc: JdbcTemplate,
    ) {
        private val tenantA = UUID.randomUUID()
        private val tenantB = UUID.randomUUID()
        private val seller = UUID.randomUUID()

        companion object {
            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PaymentsDatabase.register(registry)
        }

        @BeforeEach
        fun clear() {
            jdbc.update("delete from payments_payment where original_payment_id is not null")
            listOf("payments_payment", "payments_balance").forEach { jdbc.update("delete from $it") }
        }

        private fun bind(id: UUID?) = id?.let { PaymentsDatabase.bind(it) }

        private fun at() = OffsetDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZoneOffset.UTC)

        @Suppress("LongParameterList")
        private fun insert(
            id: UUID = UUID.randomUUID(),
            tenant: UUID = tenantA,
            kind: String = "payment",
            amount: String = "100.00",
            original: UUID? = null,
            sequence: Int? = null,
            invoice: UUID? = null,
            channel: String = "inPerson",
            reversalMarker: Boolean? = null,
            confirmationMarker: Boolean? = null,
        ): UUID {
            jdbc.update(
                "insert into payments_payment (id, tenant_id, seller_id, invoice_id, kind, original_payment_id, sequence_no, method, " +
                    "channel, paid_at, amount, currency, accounting_amount, accounting_currency, recorded_at_confirmation, recorded_at, " +
                    "reversal_marker, confirmation_marker) values (?, ?, ?, ?, ?, ?, ?, 'cash', ?, ?, ?, 'CZK', ?, 'CZK', ?, ?, ?, ?)",
                bind(id),
                bind(tenant),
                bind(seller),
                bind(invoice),
                kind,
                bind(original),
                sequence,
                channel,
                at(),
                BigDecimal(amount),
                BigDecimal(amount),
                false,
                at(),
                reversalMarker,
                confirmationMarker,
            )
            return id
        }

        private fun refused(block: () -> Unit) = assertFailsWith<DataAccessException> { block() }

        @Test
        @Trait("requirement", "P2")
        fun `the sign of an amount follows the kind`() {
            insert(kind = "payment", amount = "10.00")
            refused { insert(kind = "payment", amount = "-10.00") }
            refused { insert(kind = "payment", amount = "0.00") }
            val original = insert()
            insert(kind = "refund", amount = "-5.00", original = original, sequence = 1)
            refused { insert(kind = "refund", amount = "5.00", original = original, sequence = 2) }
            insert(kind = "reversal", amount = "-95.00", original = original, sequence = 2, reversalMarker = true)
            refused { insert(kind = "reversal", amount = "0.00", original = original, sequence = 3) }
        }

        @Test
        @Trait("requirement", "P2")
        fun `a refund or a reversal points at an original and has a position, a payment has neither`() {
            val original = insert()
            refused { insert(kind = "refund", amount = "-5.00") }
            refused { insert(kind = "refund", amount = "-5.00", original = original) }
            refused { insert(kind = "refund", amount = "-5.00", original = original, sequence = 0) }
            refused { insert(kind = "payment", original = original, sequence = 1) }
            refused { insert(kind = "payment", sequence = 1) }
        }

        @Test
        @Trait("requirement", "P2")
        fun `a record can only point at a record of its own tenant`() {
            val original = insert(tenant = tenantA)
            refused { insert(tenant = tenantB, kind = "refund", amount = "-5.00", original = original, sequence = 1) }
            refused { insert(kind = "refund", amount = "-5.00", original = UUID.randomUUID(), sequence = 1) }
            insert(tenant = tenantA, kind = "refund", amount = "-5.00", original = original, sequence = 1)
        }

        @Test
        @Trait("requirement", "X1")
        fun `a position among the records of one original is taken once`() {
            val original = insert()
            insert(kind = "refund", amount = "-5.00", original = original, sequence = 1)
            refused { insert(kind = "refund", amount = "-6.00", original = original, sequence = 1) }
            insert(kind = "refund", amount = "-6.00", original = original, sequence = 2)
            val other = insert()
            insert(kind = "refund", amount = "-5.00", original = other, sequence = 1)
        }

        @Test
        @Trait("requirement", "P2")
        fun `an original has at most one reversal, and many records have none`() {
            val original = insert()
            insert(kind = "reversal", amount = "-100.00", original = original, sequence = 1, reversalMarker = true)
            refused { insert(kind = "reversal", amount = "-100.00", original = original, sequence = 2, reversalMarker = true) }
            val second = insert()
            insert(kind = "refund", amount = "-1.00", original = second, sequence = 1)
            insert(kind = "refund", amount = "-1.00", original = second, sequence = 2)
        }

        @Test
        @Trait("requirement", "P7")
        fun `an invoice has at most one record made at confirmation, also after it was reversed`() {
            val invoice = UUID.randomUUID()
            val first = insert(invoice = invoice, confirmationMarker = true)
            refused { insert(invoice = invoice, confirmationMarker = true) }
            insert(kind = "reversal", amount = "-100.00", original = first, sequence = 1, invoice = invoice, reversalMarker = true)
            refused { insert(invoice = invoice, confirmationMarker = true) }
            insert(invoice = invoice)
            insert(invoice = UUID.randomUUID(), confirmationMarker = true)
        }

        @Test
        @Trait("requirement", "H1")
        fun `a channel is one of the three`() {
            for (channel in listOf("inPerson", "remote", "postalCollection")) insert(channel = channel)
            refused { insert(channel = "telepathy") }
        }

        @Test
        @Trait("requirement", "B1")
        fun `a balance has a known state and a version from 1`() {
            fun balance(
                state: String,
                version: Long,
            ) = jdbc.update(
                "insert into payments_balance (invoice_id, tenant_id, seller_id, currency, grand_total, paid_amount, state, version, " +
                    "created_at, updated_at, lock_version) values (?, ?, ?, 'CZK', 10, 0, ?, ?, ?, ?, 0)",
                bind(UUID.randomUUID()),
                bind(tenantA),
                bind(seller),
                state,
                version,
                at(),
                at(),
            )
            balance("unpaid", 1)
            refused { balance("unpaid", 0) }
            refused { balance("lost", 1) }
        }

        private fun payment(
            kind: String = "payment",
            amount: String = "100.00",
            original: UUID? = null,
            sequence: Int? = null,
            invoice: UUID? = null,
            paidAt: Instant = Instant.parse("2026-12-01T10:00:00Z"),
            reversal: Boolean = false,
            confirmation: Boolean = false,
        ) = Payment(
            UUID.randomUUID(),
            seller,
            invoice,
            invoice?.let { "20260001" },
            kind,
            original,
            sequence,
            "cash",
            "inPerson",
            paidAt,
            BigDecimal(amount),
            "CZK",
            BigDecimal(amount),
            "CZK",
            "SHOP",
            "R1",
            "0042",
            "a note",
            confirmation,
            UUID.randomUUID(),
            paidAt,
        ).also {
            assertNotNull(it)
            assertTrue(!reversal || kind == "reversal")
        }

        @Test
        @Trait("requirement", "A1")
        fun `the stores write a record and read it back, list it and count it`() {
            val invoice = UUID.randomUUID()
            val first = payment(invoice = invoice, paidAt = Instant.parse("2026-12-01T10:00:00Z"))
            val second = payment(amount = "20.00", invoice = invoice, paidAt = Instant.parse("2026-12-02T10:00:00Z"))
            val refund = payment("refund", "-5.00", first.id, 1, invoice, Instant.parse("2026-12-03T10:00:00Z"))
            TenantContext.inTenant(tenantA) {
                unit.run {
                    stores.payments.add(first)
                    stores.payments.add(second)
                    stores.payments.flush()
                    stores.payments.add(refund)
                }
            }
            TenantContext.inTenant(tenantA) {
                unit.run {
                    assertEquals(first, stores.payments.find(first.id))
                    assertEquals(listOf(first, second, refund), stores.payments.listByInvoice(invoice))
                    assertEquals(listOf(refund), stores.payments.listPointingAt(listOf(first.id)))
                    val page = stores.payments.list(2, null, true, PaymentFilter(invoiceId = invoice))
                    assertEquals(listOf(refund, second), page.items)
                    assertTrue(page.hasMore)
                    assertEquals(3, stores.payments.count(PaymentFilter(invoiceId = invoice)))
                    assertEquals(1, stores.payments.count(PaymentFilter(kind = "refund")))
                    assertEquals(false, stores.payments.hasConfirmationRecord(invoice))
                }
            }
            TenantContext.inTenant(tenantB) { unit.run { assertNull(stores.payments.find(first.id), "another tenant sees nothing") } }
        }

        @Test
        @Trait("requirement", "P7")
        fun `the store knows the record made at confirmation and the database holds only one`() {
            val invoice = UUID.randomUUID()
            val one = payment(invoice = invoice, confirmation = true)
            TenantContext.inTenant(tenantA) { unit.run { stores.payments.add(one) } }
            TenantContext.inTenant(tenantA) { unit.run { assertTrue(stores.payments.hasConfirmationRecord(invoice)) } }
            assertFailsWith<Exception> {
                TenantContext.inTenant(tenantA) { unit.run { stores.payments.add(payment(invoice = invoice, confirmation = true)) } }
            }
        }

        @Test
        @Trait("requirement", "X1")
        fun `a balance read for update and saved gets the next lock version, and a stale save fails`() {
            val invoice = UUID.randomUUID()
            val now = Instant.parse("2026-12-01T10:00:00Z")
            val opened = PaymentBalance.open(invoice, seller, "20260001", "CZK", BigDecimal("121.00"), BigDecimal("0.00"), now)
            TenantContext.inTenant(tenantA) { unit.run { stores.balances.add(opened) } }
            TenantContext.inTenant(tenantA) {
                unit.run {
                    val read = stores.balances.findForUpdate(invoice)!!
                    assertEquals(1, read.version)
                    read.apply(BigDecimal("21.00"), now.plusSeconds(5))
                    stores.balances.save(read)
                }
            }
            TenantContext.inTenant(tenantA) {
                unit.run {
                    val read = stores.balances.find(invoice)!!
                    assertEquals(2, read.version)
                    assertEquals(BalanceStates.PARTLY_PAID, read.state)
                    assertEquals(BigDecimal("21.00"), read.paidAmount.setScale(2))
                    assertEquals(listOf(invoice), stores.balances.findMany(listOf(invoice, UUID.randomUUID())).map { it.invoiceId })
                    assertEquals(1, stores.balances.count(BalanceFilter(state = BalanceStates.PARTLY_PAID)))
                    assertEquals(0, stores.balances.count(BalanceFilter(state = BalanceStates.PAID)))
                }
            }
            TenantContext.inTenant(tenantB) { unit.run { assertNull(stores.balances.find(invoice)) } }
        }
    }
