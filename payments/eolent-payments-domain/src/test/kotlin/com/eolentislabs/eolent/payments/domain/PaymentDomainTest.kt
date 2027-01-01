package com.eolentislabs.eolent.payments.domain

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The rules of the domain without a framework: money, states and the balance. */
class PaymentDomainTest {
    private fun d(text: String) = BigDecimal(text)

    @Test
    @Trait("requirement", "P5")
    fun `the state follows the sum against the grand total`() {
        assertEquals(BalanceStates.UNPAID, BalanceStates.of(d("121.00"), d("0.00")))
        assertEquals(
            BalanceStates.UNPAID,
            BalanceStates.of(d("121.00"), d("-5.00")),
            "refunds beyond what was paid cannot happen, but are not paid",
        )
        assertEquals(BalanceStates.PARTLY_PAID, BalanceStates.of(d("121.00"), d("0.01")))
        assertEquals(BalanceStates.PAID, BalanceStates.of(d("121.00"), d("121")), "scale does not matter")
        assertEquals(BalanceStates.OVERPAID, BalanceStates.of(d("121.00"), d("121.01")))
        assertEquals(BalanceStates.PAID, BalanceStates.of(d("0.00"), d("0.00")), "a grand total of zero is paid")
    }

    @Test
    @Trait("requirement", "B4")
    fun `B4 the credited total changes what is due, once however often it is told`() {
        val now = Instant.parse("2026-12-15T10:00:00Z")
        val balance = PaymentBalance.open(UUID.randomUUID(), UUID.randomUUID(), "1", "CZK", d("121.00"), d("50.00"), now)

        assertTrue(balance.credit(d("-21.00"), now))
        assertFalse(balance.credit(d("-21.0"), now))
        assertEquals(
            listOf(BalanceStates.PARTLY_PAID, "50.00", "2"),
            listOf(balance.state, balance.outstanding.toPlainString(), "${balance.version}"),
        )

        assertTrue(balance.credit(d("-121.00"), now))
        assertEquals(BalanceStates.OVERPAID, balance.state)
        assertEquals(BalanceStates.PAID, BalanceStates.of(d("-9.00"), d("0.00")), "over-credited old data, nothing paid")
    }

    @Test
    @Trait("requirement", "R3")
    fun `an accounting amount is rounded half away from zero to two decimals`() {
        assertEquals(d("250.25"), Payment.accountingAmountFor(d("10.01"), d("25")))
        assertEquals(d("0.13"), Payment.accountingAmountFor(d("0.01"), d("12.5")), "0.125 goes up")
        assertEquals(d("-0.13"), Payment.accountingAmountFor(d("-0.01"), d("12.5")), "-0.125 goes down: away from zero")
        assertEquals(d("0.12"), Payment.accountingAmountFor(d("0.01"), d("12.4999")))
    }

    @Test
    @Trait("requirement", "R1")
    fun `an amount has at most two decimals and at most 12 digits before them`() {
        assertTrue(MoneyRules.hasValidDecimals(d("1.20")))
        assertTrue(MoneyRules.hasValidDecimals(d("1.2")))
        assertTrue(MoneyRules.hasValidDecimals(d("100")))
        assertFalse(MoneyRules.hasValidDecimals(d("1.201")))
        assertTrue(MoneyRules.hasValidDecimals(d("1.200")), "trailing zeros are no decimals")
        assertEquals(d("999999999999.99"), MoneyRules.max)
        assertTrue(PaymentMethods.isValid("cash") && !PaymentMethods.isValid("gold"))
        assertTrue(PaymentChannels.isValid("remote") && !PaymentChannels.isValid("none"))
    }

    @Test
    @Trait("requirement", "B1")
    fun `a balance starts at version 1 with its first record and every change adds one`() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        val invoice = UUID.randomUUID()
        val balance = PaymentBalance.open(invoice, UUID.randomUUID(), "20260001", "CZK", d("121.00"), d("0.00"), now)
        assertEquals(1, balance.version)
        assertEquals(BalanceStates.UNPAID, balance.state)
        assertEquals(d("121.00"), balance.outstanding)
        balance.apply(d("21.00"), now.plusSeconds(1))
        assertEquals(2, balance.version)
        assertEquals(BalanceStates.PARTLY_PAID, balance.state)
        assertEquals(d("100.00"), balance.outstanding)
        balance.apply(d("-1.00"), now.plusSeconds(2))
        assertEquals(3, balance.version, "a refund is a change too")
        balance.apply(d("101.00"), now.plusSeconds(3))
        assertEquals(BalanceStates.PAID, balance.state)
        assertEquals(0, balance.outstanding.signum())
        balance.apply(d("5.00"), now.plusSeconds(4))
        assertEquals(BalanceStates.OVERPAID, balance.state)
        assertEquals(0, balance.outstanding.signum(), "the surplus is the paid amount, never a negative outstanding")
        assertEquals(d("126.00"), balance.paidAmount)
        assertEquals(now.plusSeconds(4), balance.updatedAt)
    }

    @Test
    @Trait("requirement", "B1")
    fun `a balance opened by a record starts with that record at version 1`() {
        val now = Instant.parse("2026-12-01T10:00:00Z")
        val balance = PaymentBalance.open(UUID.randomUUID(), UUID.randomUUID(), null, "EUR", d("50.00"), d("50.00"), now)
        assertEquals(1, balance.version)
        assertEquals(BalanceStates.PAID, balance.state)
    }
}
