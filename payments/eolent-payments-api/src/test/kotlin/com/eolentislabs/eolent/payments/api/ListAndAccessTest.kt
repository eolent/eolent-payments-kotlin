package com.eolentislabs.eolent.payments.api

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Listing and reading records, and who may (PRD A1, X2). */
class ListAndAccessTest : PaymentsTest() {
    private fun record(
        seller: String,
        paidAt: String,
        amount: Int,
        method: String = "cash",
    ) = f.record(
        mapOf(
            "sellerId" to seller,
            "method" to method,
            "paidAt" to paidAt,
            "amount" to amount,
            "currency" to "CZK",
            "channel" to "inPerson",
        ),
    )

    @Test
    @Trait("requirement", "A1")
    fun `records are listed latest paidAt first, filtered by seller, invoice, kind, method, channel and a range of paidAt`() {
        val seller = f.seller().id()
        val first = record(seller, "2026-11-01T10:00:00Z", 10)
        val second = record(seller, "2026-11-02T10:00:00Z", 20, "card")
        val third = record(seller, "2026-11-03T10:00:00Z", 30)
        val refund = f.refund(third.id(), mapOf("method" to "bankTransfer", "paidAt" to "2026-11-04T10:00:00Z", "amount" to 5))
        val all = admin.get("/api/v1/payments?filter[sellerId]=$seller&includeTotal=true")
        assertEquals(200, all.status, "${all.body}")
        assertEquals(listOf(refund.id(), third.id(), second.id(), first.id()), all.items.map { it["id"] })
        assertEquals(4, (all.body["totalCount"] as Number).toInt())
        val ascending = admin.get("/api/v1/payments?filter[sellerId]=$seller&sort=paidAt")
        assertEquals(listOf(first.id(), second.id(), third.id(), refund.id()), ascending.items.map { it["id"] })

        fun ids(query: String) =
            admin
                .get("/api/v1/payments?filter[sellerId]=$seller&$query")
                .also {
                    assertEquals(200, it.status, "$query ${it.body}")
                }.items
                .map { it["id"] }
        assertEquals(listOf(refund.id()), ids("filter[kind]=refund"))
        assertEquals(listOf(second.id()), ids("filter[method]=card"))
        assertEquals(listOf(refund.id()), ids("filter[channel]=remote"))
        assertEquals(
            listOf(third.id(), second.id()),
            ids("filter[paidAt][gte]=2026-11-02T10:00:00Z&filter[paidAt][lt]=2026-11-04T10:00:00Z"),
        )
        assertEquals(listOf(third.id()), ids("filter[paidAt][gt]=2026-11-02T10:00:00Z&filter[paidAt][lte]=2026-11-03T10:00:00Z"))
        assertEquals(emptyList(), ids("filter[invoiceId]=${UUID.randomUUID()}"))
        assertEquals(400, admin.get("/api/v1/payments?filter[sellerId]=nope").status)
        assertEquals(400, admin.get("/api/v1/payments?sort=amount").status)
    }

    @Test
    @Trait("requirement", "A1")
    fun `a list is read page by page with a cursor and a record is read with its refunds and its reversal`() {
        val seller = f.seller().id()
        val ids = (1..3).map { record(seller, "2026-10-0${it}T10:00:00Z", it * 10).id() }
        val page = admin.get("/api/v1/payments?filter[sellerId]=$seller&limit=2")
        assertEquals(listOf(ids[2], ids[1]), page.items.map { it["id"] })
        val cursor = page.body["nextCursor"]
        assertNotNull(cursor)
        val next = admin.get("/api/v1/payments?filter[sellerId]=$seller&limit=2&cursor=$cursor")
        assertEquals(listOf(ids[0]), next.items.map { it["id"] })
        assertEquals(null, next.body["nextCursor"])
        assertEquals(
            400,
            admin.get("/api/v1/payments?filter[sellerId]=${UUID.randomUUID()}&limit=2&cursor=$cursor").status,
            "a cursor belongs to its filter",
        )

        val refundA = f.refund(ids[2], mapOf("method" to "cash", "paidAt" to f.now(), "amount" to 5))
        val refundB = f.refund(ids[2], mapOf("method" to "cash", "paidAt" to f.now(), "amount" to 6))
        val detail = admin.get("/api/v1/payments/${ids[2]}")
        assertEquals(
            listOf(refundA.id(), refundB.id()),
            (detail.body["refunds"] as List<*>).map {
                (it as Map<*, *>)["id"]
            },
            "in the order they were made",
        )
        val reversal = f.reverse(refundA.id())
        val ofRefund = admin.get("/api/v1/payments/${refundA.id()}")
        assertEquals(reversal.id(), (ofRefund.body["reversal"] as Map<*, *>)["id"])
        assertEquals(emptyList<Any>(), ofRefund.body["refunds"])
        assertEquals(404, admin.get("/api/v1/payments/${UUID.randomUUID()}").status)
        assertEquals(404, admin.get("/api/v1/payments/not-a-uuid").status)
    }

    @Test
    @Trait("requirement", "X2")
    fun `reading needs its permission, and a caller who may not record, refund or reverse is refused`() {
        val seller = f.seller().id()
        val payment = record(seller, "2026-11-01T10:00:00Z", 10)
        for (path in listOf(
            "/api/v1/payments",
            "/api/v1/payments/${payment.id()}",
            "/api/v1/payment-balances",
            "/api/v1/payment-balances/${UUID.randomUUID()}",
        )) {
            assertEquals(403, nobody.get(path).status, path)
            assertEquals(401, anonymous.get(path).status, path)
        }
        val key = mapOf("Idempotency-Key" to "x-${f.unique()}")
        assertEquals(
            403,
            nobody
                .call(
                    "POST",
                    "/api/v1/payments/${payment.id()}/refunds",
                    mapOf(
                        "method" to "cash",
                        "paidAt" to f.now(),
                        "amount" to 1,
                    ),
                    headers = key,
                ).status,
        )
        assertEquals(
            403,
            nobody.call("POST", "/api/v1/payments/${payment.id()}/actions/reverse", mapOf("paidAt" to f.now()), headers = key).status,
        )
        assertTrue(admin.get("/api/v1/payments/${payment.id()}").status == 200)
        assertEquals(
            0,
            jdbc.queryForObject(
                "select count(*) from payments_payment where kind <> 'payment' and original_payment_id = ?",
                Int::class.java,
                PaymentsDatabase.bind(UUID.fromString(payment.id())),
            ),
            "nothing was recorded",
        )
    }
}
