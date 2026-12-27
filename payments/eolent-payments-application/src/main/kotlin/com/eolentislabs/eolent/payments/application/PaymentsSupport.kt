package com.eolentislabs.eolent.payments.application

import com.eolentislabs.eolent.kernel.audit.AuditChanges
import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.ErrorCode
import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.ConcurrencyConflictException
import com.eolentislabs.eolent.kernel.persistence.UniqueViolationException
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

internal const val MODULE = "payments"

internal fun notFound(): Nothing = throw NotFoundException()

/** The databases keep a microsecond; what is returned is what is stored. */
internal fun Instant.micros(): Instant = truncatedTo(ChronoUnit.MICROS)

/**
 * Where the use cases run: serializable transactions, repeated from a fresh read when a unique index is raced (the repeat
 * sees the winner and answers with the full message), as PRD X1 asks of concurrent records.
 */
internal object PaymentTransactions {
    private const val ATTEMPTS = 3

    fun <T> run(
        unit: UnitOfWork,
        work: (Outbox) -> T,
    ): T {
        var attempt = 1
        while (true) {
            try {
                return unit.runSerializable(work)
            } catch (violation: UniqueViolationException) {
                // A record's place among the records of its original, or the one record made at confirmation, was taken by a
                // request that committed first: the next attempt reads what it wrote.
                if (attempt >=
                    ATTEMPTS
                ) {
                    throw ConcurrencyConflictException("The record or its balance was taken by a concurrent request.", violation)
                }
                attempt++
            }
        }
    }
}

/** The validation answers of the module: platform items for the shape of a value, `Payments.*` codes for its own rules. */
internal object Refusals {
    fun pointer(field: String?): ProblemLocation = if (field == null) ProblemLocation.Request else ProblemLocation.Pointer("/$field")

    fun item(
        code: ErrorCode,
        field: String? = null,
    ): ValidationItem = ValidationItem(code, pointer(field))

    fun item(
        code: String,
        field: String? = null,
    ): ValidationItem = item(ErrorCode(code), field)

    /** A refusal of the rule named by [code], at a field of the body. */
    fun refuse(
        code: String,
        field: String? = null,
    ): Nothing = throw ValidationException(listOf(item(code, field)))

    /** A refusal about a parameter of the path (the `paymentId` of the request). */
    fun refuseParameter(
        code: String,
        parameter: String,
    ): Nothing = throw ValidationException(listOf(ValidationItem(ErrorCode(code), ProblemLocation.Parameter(parameter))))
}

/** Collects the violations of a request and refuses them together, as the platform's validation error. */
internal class Violations {
    private val items = mutableListOf<ValidationItem>()

    fun required(
        field: String,
        value: Any?,
    ): Boolean {
        val missing = value == null || (value is String && value.isBlank())
        if (missing) items += Refusals.item(PlatformErrors.Items.REQUIRED, field)
        return !missing
    }

    fun tooLong(
        field: String,
        value: String?,
        max: Int,
    ) {
        if (value != null && value.length > max) items += Refusals.item(PlatformErrors.Items.TOO_LONG, field)
    }

    fun check(
        field: String,
        ok: Boolean,
    ) {
        if (!ok) items += Refusals.item(PlatformErrors.Items.INVALID, field)
    }

    fun throwIfAny() {
        if (items.isNotEmpty()) throw ValidationException(items.toList())
    }
}

/** The audit entries of the module's records: the change set of a flat snapshot, with the free note kept out of it. */
internal class PaymentsAudit(
    private val trail: AuditTrail?,
) {
    fun created(
        outbox: Outbox,
        entity: String,
        id: UUID,
        after: ObjectNode,
    ) {
        trail?.recordChange(outbox, MODULE, entity, AuditKind.CREATE, id.toString(), AuditChanges.between(null, after, SENSITIVE))
    }

    companion object {
        private val SENSITIVE = listOf("note")

        fun node(vararg properties: Pair<String, Any?>): ObjectNode {
            val node = JsonNodeFactory.instance.objectNode()
            for ((name, value) in properties) node.put(name, value?.toString())
            return node
        }
    }
}
