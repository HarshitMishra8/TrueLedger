package com.trueledger.reconciliation.service;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** No reconciliation report with the given id. 404 {@code RECONCILIATION_REPORT_NOT_FOUND}. */
public class ReconciliationReportNotFoundException extends ApiException {

    public ReconciliationReportNotFoundException(UUID id) {
        super(ErrorCode.RECONCILIATION_REPORT_NOT_FOUND, "Reconciliation report " + id + " was not found");
    }
}
