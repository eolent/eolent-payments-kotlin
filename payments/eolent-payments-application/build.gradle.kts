plugins { id("eolent.kotlin-library") }

description = "Eolent Payments module, application layer: the use cases, the event subscribers and the store ports."

dependencies {
    api(project(":payments:eolent-payments-domain"))
    api(project(":payments:eolent-payments-contracts"))
    api(libs.eolent.kernel)
    // Invoicing is used only through its contracts (hub ADR 0009).
    api(libs.eolent.invoicing.contracts)
}
