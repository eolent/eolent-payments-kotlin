package com.eolentislabs.eolent.payments.infrastructure

import com.eolentislabs.eolent.data.ModuleSchema
import jakarta.persistence.EntityManager
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.ByteBuffer
import java.util.UUID

/** The application of the data tests: Boot's auto-configuration with Eolent's, the module's tables and stores, on one real database. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
open class PaymentsTestApp {
    @Bean
    open fun paymentsSchema(): ModuleSchema = ModuleSchema("payments")

    @Bean
    open fun paymentsStores(em: EntityManager): PaymentsStores = PaymentsStores(em)
}

/** The database of this run: -Peolent.db=postgres:18 (or mysql:9.7); one container for every test class. */
object PaymentsDatabase {
    val image: String = System.getProperty("eolent.db")?.takeIf { it.isNotBlank() } ?: "postgres:18"
    val isMySql: Boolean = image.startsWith("mysql:")

    private val container: JdbcDatabaseContainer<*> by lazy {
        val db: JdbcDatabaseContainer<*> =
            when {
                image.startsWith("postgres:") -> PostgreSQLContainer(image)
                isMySql -> MySQLContainer(image)
                else -> error("Unknown database image $image")
            }
        db.also { it.start() }
    }

    fun register(registry: DynamicPropertyRegistry) {
        registry.add("spring.datasource.url") { container.jdbcUrl }
        registry.add("spring.datasource.username") { container.username }
        registry.add("spring.datasource.password") { container.password }
        registry.add("spring.flyway.enabled") { "false" }
        registry.add("spring.jpa.open-in-view") { "false" }
        registry.add("eolent.data.outbox.dispatch") { "false" }
    }

    /** A UUID as raw JDBC binds it: MySQL keeps UUIDs as binary(16), so the driver needs the bytes. */
    fun bind(uuid: UUID): Any =
        if (isMySql) {
            ByteBuffer
                .allocate(16)
                .putLong(uuid.mostSignificantBits)
                .putLong(uuid.leastSignificantBits)
                .array()
        } else {
            uuid
        }
}
