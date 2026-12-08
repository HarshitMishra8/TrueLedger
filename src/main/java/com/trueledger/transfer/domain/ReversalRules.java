package com.trueledger.transfer.domain;

import java.util.List;
import java.util.UUID;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.ledger.domain.EntryDirection;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;

/**
 * Pure rules for reversing a transaction (no Spring, no database).
 *
 * <p>A reversal is a NEW transaction whose postings mirror the original's: same accounts,
 * same amounts, opposite directions. Original + reversal net to zero for every account,
 * and both stay in the ledger forever (nothing is updated or deleted).
 *
 * <pre>
 *   Deposit ₹500 to A:   DEBIT SYSTEM_CASH 500, CREDIT A 500
 *   Its reversal:        CREDIT SYSTEM_CASH 500, DEBIT A 500
 * </pre>
 */
public final class ReversalRules {

    private ReversalRules() {
    }

    /** Only original business events can be reversed, never a REVERSAL (no reversal chains). */
    public static void requireReversibleType(UUID transactionId, TransactionType type) {
        if (type == TransactionType.REVERSAL) {
            throw ReversalRejectedException.notReversible(transactionId);
        }
    }

    /**
     * CLOSED accounts are retired and must not receive or lose money. FROZEN accounts ARE
     * allowed: pulling a fraudulent deposit back out of a frozen account is the typical case.
     */
    public static void requireNotClosed(Account account) {
        if (account.getStatus() == AccountStatus.CLOSED) {
            throw MoneyMovementRejectedException.accountNotActive(account.getId());
        }
    }

    /** The mirrored postings: each original line with its direction flipped. */
    public static List<Posting> mirror(List<Posting> original) {
        if (original.isEmpty()) {
            throw new IllegalArgumentException("A transaction always has entries; nothing to mirror");
        }
        return original.stream()
                .map(p -> new Posting(p.accountId(), opposite(p.direction()), p.amount()))
                .toList();
    }

    static EntryDirection opposite(EntryDirection direction) {
        return direction == EntryDirection.DEBIT ? EntryDirection.CREDIT : EntryDirection.DEBIT;
    }
}
