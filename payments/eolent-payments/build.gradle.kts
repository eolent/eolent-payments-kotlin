plugins { id("eolent.kotlin-library") }

description = "Eolent Payments module: payments, refunds, reversals and the balance of each invoice. The artifact an application installs."

dependencies { api(project(":payments:eolent-payments-api")) }
