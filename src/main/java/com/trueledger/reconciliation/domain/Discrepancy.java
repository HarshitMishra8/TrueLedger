package com.trueledger.reconciliation.domain;

import java.util.Map;
import java.util.Objects;

/**
 * One thing a reconciliation check found wrong. Stored in reconciliation_reports.discrepancies
 * (JSONB) and returned by the reports API.
 *
 * @param check        name of the check that found it, e.g. ACCOUNT_BALANCE_MATCHES_ENTRIES
 * @param resourceType what is wrong: ACCOUNT, TRANSACTION, ENTRY, LEDGER (whole ledger) or CHECK
 * @param resourceId   its id, or null for LEDGER/CHECK
 * @param message      human-readable explanation
 * @param details      the numbers behind it (amounts in paise), for investigation
 */
public record Discrepancy(String check, String resourceType, String resourceId, String message,
        Map<String, Object> details) {

    public Discrepancy {
        Objects.requireNonNull(check, "check");
        Objects.requireNonNull(resourceType, "resourceType");
        Objects.requireNonNull(message, "message");
        details = details == null ? Map.of() : Map.copyOf(details);
    }
}
