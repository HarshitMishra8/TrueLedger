package com.trueledger.ledger.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.EntryDirection;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.service.PostedTransaction;

/**
 * Public view of a ledger transaction, returned by the money-movement POSTs and by
 * {@code GET /api/v1/transactions/{id}}.
 *
 * <p>Entries deliberately have NO balanceAfter: a transfer's response would otherwise show
 * the sender the receiver's balance (and a deposit would reveal SYSTEM_CASH). Balances are
 * only visible in each account's own statement.
 *
 * @param amount total moved = sum of the DEBIT entries (equal to the credits)
 */
public record TransactionResponse(
        UUID id,
        TransactionType type,
        String currency,
        String amount,
        String description,
        UUID reversesTransactionId,
        Instant createdAt,
        List<EntryResponse> entries) {

    public record EntryResponse(UUID accountId, EntryDirection direction, String amount) {
    }

    public static TransactionResponse from(PostedTransaction posted) {
        LedgerTransaction txn = posted.transaction();
        String currency = txn.getCurrency();
        Money total = Money.zero(currency);
        for (LedgerEntry e : posted.entries()) {
            if (e.getDirection() == EntryDirection.DEBIT) {
                total = total.plus(e.getAmount(currency));
            }
        }
        List<EntryResponse> entries = posted.entries().stream()
                .map(e -> new EntryResponse(e.getAccountId(), e.getDirection(), e.getAmount(currency).toDecimalString()))
                .toList();
        return new TransactionResponse(txn.getId(), txn.getType(), currency, total.toDecimalString(),
                txn.getDescription(), txn.getReversesTransactionId(), txn.getCreatedAt(), entries);
    }
}
