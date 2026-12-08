package com.trueledger.ledger.service;

import java.util.List;

import com.trueledger.ledger.repository.StatementLine;

/**
 * One page of an account statement.
 *
 * @param currency   the account's currency (entries store none; amounts are in paise)
 * @param nextCursor pass as {@code before} to get the next (older) page; null on the last page
 */
public record StatementPage(String currency, List<StatementLine> lines, Long nextCursor) {

    public StatementPage {
        lines = List.copyOf(lines);
    }
}
