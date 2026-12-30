plugins { id("eolent.kotlin-library") }

description =
    "Eolent Payments module: the writer that loads the payments of an old system (hub spec/load.md). For a load program, " +
    "never for a web application."

dependencies {
    api(project(":payments:eolent-payments-application"))
    api(project(":payments:eolent-payments-infrastructure"))
    api(libs.eolent.kernel.load)
}

dependencies {
    testImplementation(project(":payments:eolent-payments"))
    testImplementation(libs.eolent.invoicing)
    testImplementation(libs.eolent.invoicing.load)
    testImplementation(libs.eolent.parties)
    testImplementation(libs.eolent.parties.load)
    testImplementation(libs.eolent.kernel.data.postgresql)
    testImplementation(libs.eolent.kernel.data.mysql)
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("org.springframework.boot:spring-boot-starter-flyway")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-mysql")
    testRuntimeOnly("org.postgresql:postgresql")
    // GPLv2 with the Universal FOSS Exception: test scope only, never in a published artifact (hub ADR 0014, decision 5).
    testRuntimeOnly("com.mysql:mysql-connector-j")
}

tasks.test {
    // One database per run: -Peolent.db=postgres:18 (or mysql:9.7, ...).
    systemProperty("eolent.db", providers.gradleProperty("eolent.db").getOrElse("postgres:18"))
}
