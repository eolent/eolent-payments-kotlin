# Changelog

All notable changes to this repository. The format follows [Keep a Changelog](https://keepachangelog.com); versions follow [SemVer](https://semver.org).

## [Unreleased]

**Credit notes change what is due** (PRD B4). When a credit note is confirmed, the balance of the invoice takes its credited total: a fully credited invoice owes nothing and is `paid`, a partly credited one owes the rest, and money already paid above that shows as `overpaid`. A balance has `creditedTotal` and `amountDue`; `payments.invoice.balance-changed` carries `creditedTotal`; `payments.invoice.paid` has no `paymentId`, `kind` and `paidAt` when a credit note settled the invoice. The migration `V2__credited_total` adds the column `credited_total` to `payments_balance` (default 0). Balances of invoices credited before the upgrade take the credited total with the next credit note only. Needs an Invoicing whose lookup gives the credited total.

## [0.2.0-alpha.19] - 2026-12-28

**Upgrade from `0.2.0-alpha.18`:** raise the kernel, `eolent-parties`, `eolent-invoicing` and `eolent-payments` to `0.2.0-alpha.19` (they are released at one version).

- Released with every kernel release at the kernel's version (hub ADR 0024); no change of its own. It builds on the kernel, Parties and Invoicing `0.2.0-alpha.19` and has the manifest, operations and OpenAPI contract of the .NET module at `0.2.0-alpha.19` (`dotnet-ref.txt`).

## [0.2.0-alpha.18] - 2026-12-28

The first version of the Kotlin Payments module (nothing to upgrade from). It builds on the kernel, Parties and Invoicing `0.2.0-alpha.18` and has the manifest, operations and OpenAPI contract of the .NET module (`dotnet-ref.txt`).

- The module: payment, refund and reversal records that are never changed or deleted, the balance of each invoice with its version and state, the events of the module, the write of the paid state to Invoicing, the lookups for other modules and the record made when an invoice is paid at confirmation. All seven operations are served and `ContractTest` compares each of them with the golden OpenAPI file; every requirement of the PRD but the screens (H3) has a tagged test and CI runs the requirements check with `--fail-on-missing --allow-missing H3`.
- The tables on PostgreSQL and MySQL, with the unique indexes that settle races between two requests (a refund or a reversal takes a position among the records of its original, once). On MySQL the key that makes a record point at a record of its own tenant is written `(id, tenant_id)`, because MySQL does not enforce a self-referencing key written the other way round.
- The messages of the module in German, Spanish, French, Italian, Brazilian Portuguese, Polish, Dutch, Slovak, Japanese and Simplified Chinese (ten files copied from the .NET module, machine drafts that are unreviewed); the `languages` job of CI expects all twelve languages.
