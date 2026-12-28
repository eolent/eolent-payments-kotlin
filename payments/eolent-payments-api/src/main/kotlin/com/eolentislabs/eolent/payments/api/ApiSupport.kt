package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.payments.application.PaymentPosition
import com.eolentislabs.eolent.web.api.ListRequest
import jakarta.servlet.http.HttpServletRequest
import java.time.Instant
import java.util.UUID

internal fun invalidParameter(name: String) = ValidationException.of(PlatformErrors.Items.INVALID, ProblemLocation.Parameter(name))

// An id that is not a UUID names nothing, like an id of another tenant: the same 404.
internal fun id(text: String): UUID =
    runCatching { UUID.fromString(text) }.getOrNull()?.takeIf { it.toString() == text.lowercase() } ?: throw NotFoundException()

/**
 * The platform accepts the key and replays a repeat; it does not require one. Recording, refunding and reversing require it
 * (PRD R4), and the check comes before the body is looked at.
 */
internal fun HttpServletRequest.requireIdempotencyKey() {
    if (getHeader(IDEMPOTENCY_KEY).isNullOrBlank()) {
        throw ValidationException.of(PlatformErrors.Items.REQUIRED, ProblemLocation.Parameter(IDEMPOTENCY_KEY))
    }
}

private const val IDEMPOTENCY_KEY = "Idempotency-Key"

/** One value of a `filter[name]`, or null when it is not given. */
internal fun ListRequest.single(name: String): Any? = equal[name]?.singleOrNull()

internal fun ListRequest.uuidFilter(name: String): UUID? =
    single(
        name,
    )?.let { it as? UUID ?: runCatching { UUID.fromString(it.toString()) }.getOrNull() ?: throw invalidParameter("filter[$name]") }

internal fun ListRequest.textFilter(name: String): String? = single(name)?.toString()

/** The bound `gte`, `gt`, `lte` or `lt` of a filter on a time. */
internal fun ListRequest.bound(
    property: String,
    operator: String,
): Instant? = ranges.firstOrNull { it.property == property && it.operator == operator }?.value as? Instant

/** The cursor's position of a payment list: when the last item was paid, and its id. */
internal fun position(request: ListRequest): PaymentPosition? {
    val values = request.after.takeIf { it.isNotEmpty() } ?: return null
    val parsed =
        values.takeIf { it.size == 2 }?.let { (paidAt, id) ->
            runCatching { PaymentPosition(Instant.parse(paidAt), UUID.fromString(id)) }.getOrNull()
        }
    return parsed ?: throw invalidParameter("cursor")
}

internal fun balancePosition(request: ListRequest): UUID? {
    val values = request.after.takeIf { it.isNotEmpty() } ?: return null
    return values.singleOrNull()?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: throw invalidParameter("cursor")
}
