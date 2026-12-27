package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.payments.application.BalanceFilter
import com.eolentislabs.eolent.payments.application.PaymentFilter
import com.eolentislabs.eolent.payments.application.PaymentService
import com.eolentislabs.eolent.web.api.EolentList
import com.eolentislabs.eolent.web.api.ListCursors
import com.eolentislabs.eolent.web.api.ListFilter
import com.eolentislabs.eolent.web.api.ListFilterType
import com.eolentislabs.eolent.web.api.ListPage
import com.eolentislabs.eolent.web.api.ListRequest
import com.eolentislabs.eolent.web.api.page
import com.eolentislabs.eolent.web.security.EolentOperation
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** The payment operations of the manifest (`paymentsPayments*`). */
@RestController
public class PaymentsController(
    private val payments: PaymentService,
    private val cursors: ListCursors,
) {
    @GetMapping("/api/v1/payments")
    @EolentOperation("paymentsPaymentsList")
    @EolentList(
        filters =
            [
                ListFilter("sellerId", ListFilterType.UUID),
                ListFilter("invoiceId", ListFilterType.UUID),
                ListFilter("kind"),
                ListFilter("method"),
                ListFilter("channel"),
                ListFilter("paidAt", ListFilterType.DATE_TIME, range = true),
            ],
        sortable = ["paidAt"],
        defaultSort = "-paidAt",
    )
    public fun list(request: ListRequest): ListPage<PaymentResponse> {
        val sort = request.sort.singleOrNull()
        if (sort == null || sort.property != "paidAt") throw invalidParameter("sort")
        val filter =
            PaymentFilter(
                request.uuidFilter("sellerId"),
                request.uuidFilter("invoiceId"),
                request.textFilter("kind"),
                request.textFilter("method"),
                request.textFilter("channel"),
                request.bound("paidAt", "gte"),
                request.bound("paidAt", "gt"),
                request.bound("paidAt", "lte"),
                request.bound("paidAt", "lt"),
            )
        val total = if (request.includeTotal) payments.count(filter) else null
        val page = payments.list(request.limit, position(request), sort.descending, filter)
        return cursors.page(
            page.items.map(::show),
            request,
            page.hasMore,
            { listOf(it.paidAt.toString(), it.id.toString()) },
            total,
        )
    }

    @PostMapping("/api/v1/payments")
    @EolentOperation("paymentsPaymentsRecord", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun record(
        @RequestBody body: RecordPaymentBody,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PaymentResponse {
        request.requireIdempotencyKey()
        return created(payments.record(body.toRequest()), response)
    }

    @GetMapping("/api/v1/payments/{paymentId}")
    @EolentOperation("paymentsPaymentsGet")
    public fun get(
        @PathVariable paymentId: String,
    ): PaymentDetailResponse {
        val detail = payments.getDetail(id(paymentId))
        return detail(show(detail.payment), detail.refunds.map(::show), detail.reversal?.let(::show))
    }

    @PostMapping("/api/v1/payments/{paymentId}/refunds")
    @EolentOperation("paymentsPaymentsRefund", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun refund(
        @PathVariable paymentId: String,
        @RequestBody body: RefundPaymentBody,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PaymentResponse {
        request.requireIdempotencyKey()
        return created(payments.refund(id(paymentId), body.toRequest()), response)
    }

    @PostMapping("/api/v1/payments/{paymentId}/actions/reverse")
    @EolentOperation("paymentsPaymentsReverse", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun reverse(
        @PathVariable paymentId: String,
        @RequestBody body: ReversePaymentBody,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PaymentResponse {
        request.requireIdempotencyKey()
        return created(payments.reverse(id(paymentId), body.toRequest()), response)
    }

    @GetMapping("/api/v1/payment-balances")
    @EolentOperation("paymentsBalancesList")
    @EolentList(
        filters = [ListFilter("invoiceId", ListFilterType.UUID), ListFilter("state")],
        sortable = ["invoiceId"],
        defaultSort = "invoiceId",
    )
    public fun listBalances(request: ListRequest): ListPage<PaymentBalanceResponse> {
        val sort = request.sort.singleOrNull()
        if (sort == null || sort.property != "invoiceId") throw invalidParameter("sort")
        val filter = BalanceFilter(request.uuidFilter("invoiceId"), request.textFilter("state"))
        val total = if (request.includeTotal) payments.countBalances(filter) else null
        val page = payments.listBalances(request.limit, balancePosition(request), sort.descending, filter)
        return cursors.page(page.items.map(::show), request, page.hasMore, { listOf(it.invoiceId.toString()) }, total)
    }

    @GetMapping("/api/v1/payment-balances/{invoiceId}")
    @EolentOperation("paymentsBalancesGet")
    public fun getBalance(
        @PathVariable invoiceId: String,
    ): PaymentBalanceResponse = show(payments.getBalanceRequired(id(invoiceId)))

    private fun created(
        payment: com.eolentislabs.eolent.payments.domain.Payment,
        response: HttpServletResponse,
    ): PaymentResponse {
        response.setHeader("Location", "/api/v1/payments/${payment.id}")
        return show(payment)
    }
}
