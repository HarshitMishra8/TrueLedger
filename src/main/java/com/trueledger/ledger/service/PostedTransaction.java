package com.trueledger.ledger.service;

import java.util.List;

import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;

/** The result of a successful posting: the header and its entries, in posting order. */
public record PostedTransaction(LedgerTransaction transaction, List<LedgerEntry> entries) {

    public PostedTransaction {
        entries = List.copyOf(entries);
    }
}
