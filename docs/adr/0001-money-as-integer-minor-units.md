# 0001. Money as integer paise; amounts as strings in the API

**Status:** Accepted

## Context
`0.1 + 0.2 != 0.3` in binary floating point. A ledger that loses even one paisa per million
operations does not reconcile. JSON numbers are also parsed as doubles by many clients
(JavaScript), so `1000000.07` can silently change in transit.

## Decision
- Store amounts as `BIGINT` minor units (paise): ₹500.00 = `50000`.
- In Java, a `Money` record (`long minorUnits`, `String currency`) whose arithmetic uses
  `Math.addExact`/`subtractExact`: overflow throws instead of wrapping to a negative number.
- The API takes and returns amounts as **strings** (`"500.00"`), parsed with `BigDecimal`.
  More than 2 decimals, zero, or negative → 400. Never rounded.
- One currency (INR) in v1; a `currency` column exists everywhere so multi-currency is additive.

## Consequences
- Exact arithmetic, cheap integer comparisons and sums in SQL.
- Range: ±9.2 × 10^16 paise, far above the ₹10,00,000 per-transaction business limit.
- Every boundary (API, DB) must convert; formatting lives in one place (`Money`).

## Alternatives rejected
- `double`/`float`: inexact.
- `BigDecimal` / `NUMERIC` everywhere: exact, but slower, and scale must be policed on every value.
- JSON numbers in the API: precision loss in clients outside our control.
