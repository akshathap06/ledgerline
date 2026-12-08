-- The ledger database is created by POSTGRES_DB; the payments service gets its own database on
-- the same server, so each service owns its schema and migrations.
create database payments owner ledger;
