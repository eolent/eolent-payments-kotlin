-- The tables of the Payments module (hub docs/prd/payments.md; the ERD is not written yet). Every table is tenant-scoped: every row
-- carries its tenant, and a record can point at another record of its own tenant only. No foreign key reaches another module's tables
-- (hub ADR 0009): the invoice and the seller are held by id.
create table payments_payment (
    id binary(16) not null primary key,
    tenant_id binary(16) not null,
    seller_id binary(16) not null,
    invoice_id binary(16) null,
    invoice_number varchar(255) null,
    kind varchar(20) not null,
    original_payment_id binary(16) null,
    -- For a refund or a reversal, its place among the records of the same original: 1 for the first. A payment has none.
    sequence_no int null,
    method varchar(20) not null,
    channel varchar(20) not null,
    paid_at datetime(6) not null,
    amount numeric(14,2) not null,
    currency char(3) not null,
    accounting_amount numeric(14,2) not null,
    accounting_currency char(3) not null,
    location_code varchar(50) null,
    register_code varchar(50) null,
    receipt_number varchar(50) null,
    note varchar(1000) null,
    recorded_at_confirmation boolean not null,
    recorded_by binary(16) null,
    recorded_at datetime(6) not null,
    -- true for a reversal and null for every other record: at most one reversal per original (P2; nulls are distinct in a unique index).
    reversal_marker boolean null,
    -- true for the record made at confirmation and null for every other: at most one per invoice, also after it was reversed (P7).
    confirmation_marker boolean null,
    -- The key with the tenant in it, so that a record can point at another record of its own tenant only. The id comes first: MySQL
    -- does not enforce a self-referencing key written as (tenant_id, id), so a record could point at another tenant's record.
    constraint uq_payments_payment_key unique (id, tenant_id),
    -- X1: the position of a refund or a reversal among the records of its original is unique, so that two requests that read the
    -- same records cannot both be saved.
    constraint uq_payments_payment_sequence unique (tenant_id, original_payment_id, sequence_no),
    constraint uq_payments_payment_reversal unique (tenant_id, original_payment_id, reversal_marker),
    constraint uq_payments_payment_confirmation unique (tenant_id, invoice_id, confirmation_marker),
    constraint fk_payments_payment_original foreign key (original_payment_id, tenant_id) references payments_payment (id, tenant_id),
    -- The sign of an amount follows the kind (PRD section 3): a payment adds, a refund takes away, a reversal takes away what a
    -- payment added and adds what a refund took.
    constraint ck_payments_payment_sign check (
        (kind = 'payment' and amount > 0 and accounting_amount > 0)
        or (kind = 'refund' and amount < 0 and accounting_amount < 0)
        or (kind = 'reversal' and amount <> 0 and accounting_amount <> 0)),
    constraint ck_payments_payment_original check (
        (kind = 'payment' and original_payment_id is null) or (kind in ('refund', 'reversal') and original_payment_id is not null)),
    constraint ck_payments_payment_sequence check (
        (kind = 'payment' and sequence_no is null) or (kind in ('refund', 'reversal') and sequence_no is not null and sequence_no >= 1)),
    constraint ck_payments_payment_channel check (channel in ('inPerson', 'remote', 'postalCollection'))
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

create index ix_payments_payment_paid on payments_payment (tenant_id, paid_at, id);
create index ix_payments_payment_seller on payments_payment (tenant_id, seller_id, paid_at);
create index ix_payments_payment_invoice on payments_payment (tenant_id, invoice_id, paid_at);

create table payments_balance (
    invoice_id binary(16) not null primary key,
    tenant_id binary(16) not null,
    seller_id binary(16) not null,
    invoice_number varchar(255) null,
    currency char(3) not null,
    grand_total numeric(14,2) not null,
    paid_amount numeric(14,2) not null,
    state varchar(20) not null,
    -- 1 when the balance comes into being and one more with every change (B1, B2).
    version bigint not null,
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    -- The concurrency token of the row: a change made against a row that another change has moved on fails instead of overwriting it (X1).
    lock_version bigint not null,
    constraint ck_payments_balance_state check (state in ('unpaid', 'partlyPaid', 'paid', 'overpaid')),
    constraint ck_payments_balance_version check (version >= 1)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_0900_bin;

create index ix_payments_balance_state on payments_balance (tenant_id, state, invoice_id);
create index ix_payments_balance_seller on payments_balance (tenant_id, seller_id);
