package com.eolentislabs.eolent.payments.infrastructure

import com.eolentislabs.eolent.data.TenantScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

// The rows of the module's tables. Tenant-scoped (Hibernate adds the tenant to every statement) and open, like every member
// of an entity, so that Hibernate can make lazy proxies. No associations: a row names another by its id.

@Entity
@Table(name = "payments_payment")
internal open class PaymentRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(name = "seller_id", nullable = false) open var sellerId: UUID = UUID(0, 0),
    @field:Column(name = "invoice_id") open var invoiceId: UUID? = null,
    @field:Column(name = "invoice_number", length = 255) open var invoiceNumber: String? = null,
    @field:Column(nullable = false, length = 20) open var kind: String = "",
    @field:Column(name = "original_payment_id") open var originalPaymentId: UUID? = null,
    @field:Column(name = "sequence_no") open var sequenceNo: Int? = null,
    @field:Column(nullable = false, length = 20) open var method: String = "",
    @field:Column(nullable = false, length = 20) open var channel: String = "",
    @field:Column(name = "paid_at", nullable = false) open var paidAt: Instant = Instant.EPOCH,
    @field:Column(nullable = false, precision = 14, scale = 2) open var amount: BigDecimal = BigDecimal.ZERO,
    @field:Column(nullable = false, length = 3) open var currency: String = "",
    @field:Column(
        name = "accounting_amount",
        nullable = false,
        precision = 14,
        scale = 2,
    ) open var accountingAmount: BigDecimal = BigDecimal.ZERO,
    @field:Column(name = "accounting_currency", nullable = false, length = 3) open var accountingCurrency: String = "",
    @field:Column(name = "location_code", length = 50) open var locationCode: String? = null,
    @field:Column(name = "register_code", length = 50) open var registerCode: String? = null,
    @field:Column(name = "receipt_number", length = 50) open var receiptNumber: String? = null,
    @field:Column(length = 1000) open var note: String? = null,
    @field:Column(name = "recorded_at_confirmation", nullable = false) open var recordedAtConfirmation: Boolean = false,
    @field:Column(name = "recorded_by") open var recordedBy: UUID? = null,
    @field:Column(name = "recorded_at", nullable = false) open var recordedAt: Instant = Instant.EPOCH,
    /** true for a reversal and null for every other record: a unique index over it allows one reversal per original (P2). */
    @field:Column(name = "reversal_marker") open var reversalMarker: Boolean? = null,
    /** true for the record made at confirmation and null for every other: a unique index allows one per invoice (P7). */
    @field:Column(name = "confirmation_marker") open var confirmationMarker: Boolean? = null,
) : TenantScopedEntity()

@Entity
@Table(name = "payments_balance")
internal open class BalanceRow(
    @field:Id @field:Column(name = "invoice_id") open var invoiceId: UUID = UUID(0, 0),
    @field:Column(name = "seller_id", nullable = false) open var sellerId: UUID = UUID(0, 0),
    @field:Column(name = "invoice_number", length = 255) open var invoiceNumber: String? = null,
    @field:Column(nullable = false, length = 3) open var currency: String = "",
    @field:Column(name = "grand_total", nullable = false, precision = 14, scale = 2) open var grandTotal: BigDecimal = BigDecimal.ZERO,
    @field:Column(name = "paid_amount", nullable = false, precision = 14, scale = 2) open var paidAmount: BigDecimal = BigDecimal.ZERO,
    @field:Column(nullable = false, length = 20) open var state: String = "",
    @field:Column(nullable = false) open var version: Long = 0,
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
    @field:Column(name = "updated_at", nullable = false) open var updatedAt: Instant = Instant.EPOCH,
    @field:Column(name = "credited_total", nullable = false, precision = 14, scale = 2) open var creditedTotal: BigDecimal =
        BigDecimal.ZERO,
) : TenantScopedEntity() {
    @field:Version
    @field:Column(name = "lock_version", nullable = false)
    open var lockVersion: Long = 0
}
