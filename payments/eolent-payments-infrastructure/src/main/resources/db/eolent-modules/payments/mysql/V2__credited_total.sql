-- The credited total of the credit notes of the invoice (PRD B4).
alter table payments_balance add column credited_total numeric(14, 2) not null default 0;
