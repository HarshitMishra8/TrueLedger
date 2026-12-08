package com.trueledger.ledger.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.EntryDirection;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.service.StatementPage;

/**
 * One page of an account statement, newest first.
 *
 * @param nextCursor pass as {@code ?before=} to get the next (older) page; null on the last page.
 *                   A string, not a JSON number, so JavaScript clients cannot lose precision.
 */
public record StatementResponse(UUID accountId, String currency, List<Line> items, String nextCursor) {

    /** @param balanceAfter this account's balance right after the entry */
    public record Line(UUID transactionId, TransactionType type, EntryDirection direction, String amount,
            String balanceAfter, String description, Instant createdAt) {
    }

    public static StatementResponse from(UUID accountId, StatementPage page) {
        String currency = page.currency();
        List<Line> items = page.lines().stream()
                .map(l -> new Line(l.transactionId(), l.type(), l.direction(),
                        Money.of(l.amount(), currency).toDecimalString(),
                        Money.of(l.balanceAfter(), currency).toDecimalString(),
                        l.description(), l.createdAt()))
                .toList();
        String cursor = page.nextCursor() == null ? null : page.nextCursor().toString();
        return new StatementResponse(accountId, currency, items, cursor);
    }
}
