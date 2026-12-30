# eolent-payments-kotlin

The **Payments** add-on module of [Eolent](https://github.com/eolent/eolent) for Kotlin and Spring Boot, on PostgreSQL and MySQL: the money received for sales invoices and given back (payments by bank transfer, card, cash and more), refunds, reversals of mistakes, the balance of each invoice and its paid state, which Invoicing shows too.

It is the Kotlin implementation of the specification in the hub (PRD `docs/prd/payments.md`, [ADR 0013](https://github.com/eolent/eolent/blob/main/docs/adr/0013-add-on-modules.md)), next to [eolent-payments-dotnet](https://github.com/eolent/eolent-payments-dotnet). It has the same manifest, operations and permissions as the .NET module and serves the same OpenAPI contract; [`docs/contract.md`](docs/contract.md) says how that is proved. It uses Invoicing only through `eolent-invoicing-contracts` (hub ADR 0009), from [eolent-invoicing-kotlin](https://github.com/eolent/eolent-invoicing-kotlin).

It builds on the released artifacts of [eolent-kotlin](https://github.com/eolent/eolent-kotlin) (Maven Central, group `com.eolentislabs.eolent`); the kernel is not here.

## Using it

Add `com.eolentislabs.eolent:eolent-payments` (the artifact of `payments/eolent-payments`) **and** `com.eolentislabs.eolent:eolent-invoicing` and `com.eolentislabs.eolent:eolent-parties` to the host. Payments depends only on `eolent-invoicing-contracts`, so the Invoicing module itself, and Parties under it, are the host's to add, as in the hub catalog (`dependencies`). The auto-configuration is `com.eolentislabs.eolent.payments.api.PaymentsAutoConfiguration`.

To load the payments of an old system (hub `spec/load.md`), add `com.eolentislabs.eolent:eolent-payments-load` to the load program only, never to a web application, and its `PaymentsLoadConfiguration` beside those of Parties and Invoicing.

Payments tells Invoicing the paid state of an invoice (PRD B2), and Invoicing accepts that only from a host that allows it:

```properties
eolent.invoicing.accepts-payment-state=true
```

Without it the records and balances are kept and the events are published, but the state does not reach Invoicing (the delivery of the event fails and is retried until the host allows it).

The tenant's settings are `Payments.DefaultChannel.<Method>` (`Cash`, `Card`, `BankTransfer`, ...): the channel a payment gets when the request names none (PRD H2).

## Status

Alpha, in development. Nothing is released or published yet. The plan is K3 of `KOTLIN-ADDONS-PLAN.md` in the strategy repository.

## Build

JDK 25 and Docker (the data tests start PostgreSQL and MySQL with Testcontainers).

```bash
./gradlew build                     # compile (warnings are errors), ktlint, detekt, tests on PostgreSQL 18
./gradlew test -Peolent.db=mysql:9.7
```

Licence: Apache-2.0.
