package com.trueledger.reconciliation.domain;

/** Lifecycle of a reconciliation run (matches ck_recon_status). */
public enum ReportStatus {
    /** Started, not finished (or the app died mid-run, see PROGRESS.md limitations). */
    RUNNING,
    /** Every check ran and found nothing. */
    PASSED,
    /** Every check ran; at least one discrepancy. The ledger needs investigation. */
    FAILED,
    /** At least one check could not run, so the ledger is NOT verified (even if nothing was found). */
    ERROR;

    /**
     * ERROR wins over FAILED: "could not verify" must never be reported as a clean pass, and
     * the discrepancies found before the crash are still stored in the report.
     */
    public static ReportStatus finished(int discrepancyCount, boolean anyCheckErrored) {
        if (anyCheckErrored) {
            return ERROR;
        }
        return discrepancyCount > 0 ? FAILED : PASSED;
    }
}
