package com.eolentislabs.eolent.payments.load

import com.eolentislabs.eolent.invoicing.load.InvoicingLoadConfiguration
import com.eolentislabs.eolent.kernel.tenancy.TenantDirectory
import com.eolentislabs.eolent.kernel.tenancy.TenantInfo
import com.eolentislabs.eolent.kernel.tenancy.TenantStatus
import com.eolentislabs.eolent.load.FolderLoadSource
import com.eolentislabs.eolent.load.LoadKey
import com.eolentislabs.eolent.load.LoadMapping
import com.eolentislabs.eolent.load.LoadProgram
import com.eolentislabs.eolent.load.LoadRequest
import com.eolentislabs.eolent.load.LoadResult
import com.eolentislabs.eolent.load.LoadRunnerFactory
import com.eolentislabs.eolent.parties.load.PartiesLoadConfiguration
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The application the load program is made of: Eolent's auto-configurations with the Parties and Invoicing modules. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
open class LoadedApp

/** Every tenant of a test is active. */
@Configuration(proxyBeanMethods = false)
open class ActiveTenants {
    @Bean
    open fun tenantDirectory(): TenantDirectory =
        object : TenantDirectory {
            override fun findById(id: UUID) = TenantInfo(id, "t-$id", TenantStatus.ACTIVE, "Tenant")

            override fun findBySlug(slug: String): TenantInfo? = null
        }
}

private val TENANT: UUID = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
private val KEY = LoadKey.fromBase64("ZW9sZW50LWNvbmZvcm1hbmNlLWxvYWQta2V5LTAwMDE=")
private val JSON = JsonMapper()

private val DOCUMENTS =
    """
    { "target": "Parties.Company", "from": "firms", "key": ["id"], "fields": { "name": { "column": "name" }, "country": { "value": "CZ" } } },
    { "target": "Invoicing.Seller", "from": "sellers", "key": ["id"],
      "fields": { "companyId": { "ref": "Parties.Company", "column": "firm" }, "defaultCurrency": { "value": "CZK" }, "invoiceNumberFormat": { "value": "{yyyy}{counter:0000}" },
        "creditNoteNumberFormat": { "value": "CN{counter:000}" } } },
    { "target": "Invoicing.TaxRate", "from": "rates", "key": ["id"], "fields": { "name": { "column": "name" }, "ratePercent": { "column": "percent" } } },
    { "target": "Invoicing.Invoice", "from": "bills", "key": ["id"],
      "fields": {
        "sellerId": { "ref": "Invoicing.Seller", "column": "seller" }, "customerCompanyId": { "ref": "Parties.Company", "column": "buyer" }, "documentNumber": { "column": "no" },
        "issueDate": { "column": "issued" }, "dueDate": { "column": "due" }, "totalLines": { "column": "net" }, "grandTotal": { "column": "total" }, "lines": { "column": "lines" },
        "vatRows": { "column": "vat" }, "paymentMethod": { "column": "method" }, "paymentsKnown": { "column": "known" } } }
    """.trimIndent()

private val CREDITS =
    """
    { "target": "Invoicing.Invoice", "from": "credits", "key": ["id"],
      "fields": { "documentType": { "value": "creditNote" }, "correctsInvoiceId": { "ref": "Invoicing.Invoice", "column": "bill", "table": "bills" },
        "documentNumber": { "column": "no" }, "reason": { "value": "Returned" }, "issueDate": { "column": "issued" }, "totalLines": { "column": "net" },
        "grandTotal": { "column": "total" }, "lines": { "column": "lines" }, "vatRows": { "column": "vat" } } }
    """.trimIndent()

private val PAYMENTS =
    """
    { "target": "Payments.Payment", "from": "money", "key": ["id"],
      "fields": { "invoiceId": { "ref": "Invoicing.Invoice", "column": "bill", "table": "bills" }, "amount": { "column": "amount" }, "paidOn": { "column": "received" }, "method": { "column": "how" },
        "receiptNumber": { "column": "receipt" } } },
    { "target": "Payments.Payment", "from": "paid", "key": ["id"],
      "fields": { "invoiceId": { "ref": "Invoicing.Invoice", "column": "id", "table": "bills" }, "paidOnly": { "value": true }, "paidOn": { "column": "paid_on" } } },
    { "target": "Payments.Payment", "from": "refunds", "key": ["id"],
      "fields": { "invoiceId": { "ref": "Invoicing.Invoice", "column": "bill", "table": "bills" }, "amount": { "column": "amount" }, "paidOn": { "column": "received" }, "method": { "column": "how" } } }
    """.trimIndent()

private fun mapping(vararg entries: String): String =
    """{ "mappingVersion": "1", "source": "old", "timeZone": "Europe/Prague", "entities": [ ${entries.joinToString(", ")} ] }"""

/** One database server per test run (-Peolent.db), a new database on it for every test. */
private object Server {
    val image: String = System.getProperty("eolent.db")?.takeIf { it.isNotBlank() } ?: "postgres:18"
    private val isMySql = image.startsWith("mysql:")
    private val databases = AtomicInteger()

    val container: JdbcDatabaseContainer<*> by lazy {
        val db: JdbcDatabaseContainer<*> = if (isMySql) MySQLContainer(image) else PostgreSQLContainer(image)
        db.also { it.start() }
    }

    val user: String get() = if (isMySql) "root" else container.username

    fun create(): String {
        val name = "load_${databases.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, user, container.password).use { connection ->
            connection.createStatement().use { it.execute("create database $name") }
        }
        return container.jdbcUrl.replaceFirst("/${container.databaseName}", "/$name")
    }
}

/** The load of an old system's payments beside its invoices (hub spec/load.md), on the database of the run. */
class PaymentsLoadTest {
    @TempDir
    lateinit var folder: Path

    private val hosts = mutableListOf<ConfigurableApplicationContext>()

    private fun host(): ConfigurableApplicationContext =
        LoadProgram
            .application(
                LoadedApp::class.java,
                PartiesLoadConfiguration::class.java,
                InvoicingLoadConfiguration::class.java,
                PaymentsLoadConfiguration::class.java,
                ActiveTenants::class.java,
            ).run(
                "--spring.datasource.url=${Server.create()}",
                "--spring.datasource.username=${Server.user}",
                "--spring.datasource.password=${Server.container.password}",
            ).also { hosts += it }

    @AfterTest
    fun close() = hosts.forEach { it.close() }

    private fun ConfigurableApplicationContext.load(vararg entries: String): LoadResult =
        getBean(LoadRunnerFactory::class.java)
            .runner()
            .run(LoadRequest(LoadMapping.parse(mapping(*entries)), FolderLoadSource(folder), TENANT, KEY))

    private fun ConfigurableApplicationContext.rows(sql: String): List<String> =
        JdbcClient
            .create(getBean(DataSource::class.java))
            .sql(sql)
            .query { row, _ -> (1..row.metaData.columnCount).joinToString(" ") { plain(row.getObject(it)) } }
            .list()
            .sorted()

    private fun plain(value: Any?): String =
        if (value is java.math.BigDecimal) value.stripTrailingZeros().toPlainString() else "${value ?: "-"}"

    // Of every invoice: what it says about its payment, and what the balance of Payments holds as open.
    private fun ConfigurableApplicationContext.owed(): List<String> =
        rows(
            "select i.document_number, i.payment_state, i.paid_amount, b.grand_total - b.paid_amount " +
                "from invoicing_invoice i left join payments_balance b on b.invoice_id = i.id",
        )

    private fun ConfigurableApplicationContext.payments(): List<String> =
        rows("select invoice_number, amount, method from payments_payment")

    private fun write(
        table: String,
        vararg rows: Map<String, Any?>,
    ) {
        Files.writeString(folder.resolve("$table.json"), JSON.writeValueAsString(rows.toList()))
    }

    private fun bill(
        id: Int,
        no: String,
        net: Int,
        total: String,
        known: Boolean? = null,
    ) = mapOf(
        "id" to id,
        "seller" to 1,
        "buyer" to 1,
        "no" to no,
        "issued" to "2025-01-10",
        "due" to "2025-01-24",
        "net" to net,
        "total" to total.toBigDecimal(),
        "lines" to
            JSON.writeValueAsString(listOf(mapOf("narration" to "Work", "quantity" to 1, "lineTotal" to net, "taxRate" to "old:rates:1"))),
        "vat" to """[{"ratePercent":21,"base":$net,"vat":${total.toBigDecimal() - net.toBigDecimal()}}]""",
        "method" to null,
        "known" to known,
    )

    private fun money(
        id: Int,
        bill: Int,
        amount: Int,
        received: String,
        how: String,
        receipt: String? = null,
    ) = mapOf("id" to id, "bill" to bill, "amount" to amount, "received" to received, "how" to how, "receipt" to receipt)

    private fun writeSample() {
        write("firms", mapOf("id" to 1, "name" to "Hill Farm"))
        write("sellers", mapOf("id" to 1, "firm" to 1))
        write("rates", mapOf("id" to 1, "name" to "Basic", "percent" to 21))
        write(
            "bills",
            bill(1, "20250001", 200, "242"),
            bill(2, "20250002", 100, "121"),
            bill(3, "20250003", 50, "60.5"),
            bill(4, "20250004", 100, "121"),
            bill(5, "20250005", 100, "121", known = false),
        )
        write(
            "money",
            money(1, 1, 100, "2025-01-15", "bankTransfer"),
            money(2, 1, 142, "2025-01-20", "cash"),
            money(3, 2, 121, "2025-01-18", "cash"),
            money(4, 4, 100, "2025-01-19", "cash", "7".repeat(51)),
        )
        write("paid", mapOf("id" to 3, "paid_on" to null))
        write("refunds", money(10, 2, -21, "2025-02-01", "cash"), money(11, 1, -1000, "2025-02-02", "cash"))
    }

    private fun result(result: LoadResult): Pair<List<String>, List<String>> =
        result.rejected.map { "${it.legacyId} ${it.code}" }.sorted() to
            result.marked
                .filter { it.code.startsWith("Payments.") }
                .map { "${it.legacyId} ${it.code}" }
                .sorted()

    private val owed =
        listOf(
            "20250001 paid 242 0",
            "20250002 partlyPaid 100 21",
            "20250003 paid 60.5 0",
            "20250004 unpaid 0 121",
            "20250005 - - -",
        )

    @Trait("requirement", "G1")
    @Trait("requirement", "G2")
    @Trait("requirement", "G3")
    @Trait("requirement", "G4")
    @Trait("requirement", "G5")
    @Test
    fun `G1 G2 G3 G4 G5 old payments become payments, balances and states, and a second run changes nothing`() {
        writeSample()
        val host = host()

        val (rejected, marked) = result(host.load(DOCUMENTS, PAYMENTS))

        assertEquals(listOf("old:money:4 Eolent.Validation.TooLong", "old:refunds:11 Payments.Legacy.RefundWithoutPayment"), rejected)
        assertEquals(
            listOf(
                "old:paid:3 Payments.Legacy.PaidDateUnknown",
                "old:paid:3 Payments.Legacy.PaidWithoutPayment",
                "old:refunds:10 Payments.Legacy.RefundOfPayment",
            ),
            marked,
        )
        assertEquals(owed, host.owed())
        val payments =
            listOf("20250001 100 bankTransfer", "20250001 142 cash", "20250002 -21 cash", "20250002 121 cash", "20250003 60.5 bankTransfer")
        assertEquals(payments, host.payments())
        // A load tells nobody: no event leaves it.
        assertEquals(listOf("0"), host.rows("select count(*) from eolent_outbox"))

        host.load(DOCUMENTS, PAYMENTS)

        assertEquals(owed, host.owed())
        assertEquals(payments, host.payments())
    }

    @Trait("requirement", "G4")
    @Test
    fun `G4 a payment that appears for an invoice known only as paid takes the place of the one made for it`() {
        writeSample()
        val host = host()
        host.load(DOCUMENTS, PAYMENTS)

        // Invoice 3 was only known as paid; now the old system has its payment.
        write(
            "money",
            money(1, 1, 100, "2025-01-15", "bankTransfer"),
            money(2, 1, 142, "2025-01-20", "cash"),
            money(3, 2, 121, "2025-01-18", "cash"),
            money(4, 4, 100, "2025-01-19", "cash", "7".repeat(51)),
            money(5, 3, 60, "2025-01-20", "bankTransfer"),
        )
        write("paid")

        val (_, marked) = result(host.load(DOCUMENTS, PAYMENTS))

        assertEquals(listOf("old:money:5 Payments.Legacy.PaidOnlyReplaced"), marked)
        assertEquals("20250003 partlyPaid 60 0.5", host.owed()[2])
    }

    @Trait("requirement", "G2")
    @Test
    fun `G2 an invoice known only as paid that was credited in full is listed as nothing to pay`() {
        writeSample()
        write("bills", bill(6, "20250006", 100, "121"))
        write("money")
        write("refunds")
        write("paid", mapOf("id" to 6, "paid_on" to null))
        write(
            "credits",
            mapOf(
                "id" to 1,
                "bill" to 6,
                "no" to "CN001",
                "issued" to "2025-02-01",
                "net" to -100,
                "total" to -121,
                "lines" to
                    JSON.writeValueAsString(listOf(mapOf("narration" to "Returned", "lineTotal" to -100, "taxRate" to "old:rates:1"))),
                "vat" to """[{"ratePercent":21,"base":-100,"vat":-21}]""",
            ),
        )
        val host = host()

        val loaded = host.load(DOCUMENTS, CREDITS, PAYMENTS)

        assertEquals(listOf("old:paid:6 Payments.Legacy.NothingOpen"), loaded.listed.map { "${it.legacyId} ${it.code}" })
        assertEquals(emptyList(), loaded.rejected.map { "${it.legacyId} ${it.code}" })
        assertEquals(emptyList(), host.payments())
        // A credit note took off all of it: nothing is owed (PRD B4).
        assertEquals(
            listOf("paid 0"),
            host.rows("select payment_state, paid_amount from invoicing_invoice where document_number = '20250006'"),
        )
    }

    @Trait("requirement", "G4")
    @Test
    fun `G4 invoices loaded before their payments end as those loaded with them`() {
        writeSample()
        val host = host()

        host.load(DOCUMENTS)

        // Until the payments are loaded nothing is known, so nothing is taken for unpaid.
        assertEquals((1..5).map { "2025000$it - - -" }, host.owed())

        host.load(DOCUMENTS, PAYMENTS)

        assertEquals(owed, host.owed())
    }
}
