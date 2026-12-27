package com.eolentislabs.eolent.payments.api

import com.eolentislabs.eolent.kernel.outbox.OutboxDispatcher
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.web.platform.OwnTokenIssuer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import java.util.UUID

/** The base of the HTTP tests: the host with Parties, Invoicing and Payments on a real database, and the caller and fixtures. */
@SpringBootTest(classes = [PaymentsHost::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
abstract class PaymentsTest {
    @Autowired
    lateinit var client: RestTestClient

    @Autowired
    lateinit var tokens: OwnTokenIssuer

    @Autowired
    lateinit var dispatcher: OutboxDispatcher

    @Autowired
    lateinit var jdbc: JdbcTemplate

    val admin by lazy { PrincipalCaller(client, Principals.token(tokens, Principals.ADMINISTRATOR)) }
    val nobody by lazy { PrincipalCaller(client, Principals.token(tokens, Principals.NOBODY)) }
    val anonymous by lazy { PrincipalCaller(client, null) }
    val f by lazy { Fixtures(admin, dispatcher, jdbc) }

    fun <T> inTenant(block: () -> T): T = TenantContext.inTenant(UUID.fromString(Principals.TENANT)) { block() }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun database(registry: DynamicPropertyRegistry) = PaymentsDatabase.register(registry)
    }
}
