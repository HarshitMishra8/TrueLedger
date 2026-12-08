# 0008. Modular monolith, package by feature

**Status:** Accepted

## Context
A transfer must update two accounts, write ledger entries and store the idempotency record
**atomically**. Splitting these across services would need distributed transactions or sagas.

## Decision
- One deployable Spring Boot application, one PostgreSQL database.
- Packages by feature (`account`, `ledger`, `transfer`, `idempotency`, `reconciliation`, `security`),
  each layered `api → service → domain → repository`.
- Controllers: HTTP and DTOs (Java records) only. Services: the `@Transactional` boundary. Domain:
  plain Java, unit-tested without Spring. Entities never leave the service layer.
- Flyway owns the schema; Hibernate runs with `ddl-auto: validate`; `open-in-view: false`.

## Consequences
- ACID transactions across features for free; simple to run, test and debug.
- Scales vertically; the database is the shared bottleneck (see ADR 0003, hot row).
- Feature boundaries make a later split possible, starting with read-only parts (statements, reporting).

## Alternatives rejected
- Microservices: distributed transactions/sagas for every transfer, network failure modes, far more
  infrastructure, and no benefit at this scale.
- Package by layer (`controllers/`, `services/`): a feature's code scattered across the tree.
