package com.trueledger.transfer.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.common.error.ForbiddenException;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionNotFoundException;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;
import com.trueledger.ledger.service.LedgerService;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.ledger.service.PostingRequest;
import com.trueledger.transfer.domain.ReversalRejectedException;
import com.trueledger.transfer.domain.ReversalRules;
import com.trueledger.transfer.lock.AccountLocker;

/**
 * Reverses a transaction by posting its mirror image as a new REVERSAL transaction.
 * The original rows are never changed (the ledger is append-only).
 *
 * <p>Order inside the one DB transaction, and why:
 * <ol>
 *   <li>load the original + its entries (immutable rows, so reading them unlocked is safe);</li>
 *   <li><b>lock every account it touched</b> (one ordered query, same as transfers);</li>
 *   <li><b>then</b> check "already reversed?". Two concurrent reversals of the same
 *       transaction lock the same accounts, so the second waits until the first commits;
 *       at READ COMMITTED its check then sees the first reversal and it gets 409.
 *       Checking BEFORE locking would let both pass the check;</li>
 *   <li>post the mirrored entries through LedgerService (funds check: a reversal may not
 *       overdraw, e.g. a deposit whose money was already withdrawn → 422).</li>
 * </ol>
 * Backstop: UNIQUE(reverses_transaction_id) in the DB. If the check above ever had a bug,
 * the second INSERT fails, and that is also reported as 409, never as a double refund.
 */
@Service
public class ReversalService {

    static final String UNIQUE_REVERSAL_CONSTRAINT = "uq_ledger_transactions_reverses";

    private final LedgerTransactionRepository transactions;
    private final LedgerEntryRepository entries;
    private final AccountLocker locker;
    private final LedgerService ledger;

    public ReversalService(LedgerTransactionRepository transactions, LedgerEntryRepository entries,
            AccountLocker locker, LedgerService ledger) {
        this.transactions = transactions;
        this.entries = entries;
        this.locker = locker;
        this.ledger = ledger;
    }

    /**
     * @param description optional; defaults to "Reversal of {id}"
     * @throws TransactionNotFoundException  404
     * @throws ReversalRejectedException     409 already reversed, 422 not reversible
     */
    @Transactional
    public PostedTransaction reverse(UUID originalId, String description, RequestMeta meta) {
        // Also enforced per URL in SecurityConfig; repeated here so no other caller can skip it.
        if (!meta.actor().isPrivileged()) {
            throw new ForbiddenException("Only administrators can reverse transactions");
        }
        LedgerTransaction original = transactions.findById(originalId)
                .orElseThrow(() -> new TransactionNotFoundException(originalId));
        ReversalRules.requireReversibleType(originalId, original.getType());

        String currency = original.getCurrency();
        List<Posting> originalPostings = entries.findByTransactionIdOrderByIdAsc(originalId).stream()
                .map(e -> toPosting(e, currency))
                .toList();

        Map<UUID, Account> locked = locker.lockAll(originalPostings.stream().map(Posting::accountId).toList());
        if (transactions.existsByReversesTransactionId(originalId)) { // AFTER the locks (see class doc)
            throw ReversalRejectedException.alreadyReversed(originalId);
        }
        locked.values().forEach(ReversalRules::requireNotClosed);

        PostingRequest request = new PostingRequest(TransactionType.REVERSAL, ReversalRules.mirror(originalPostings),
                description != null ? description : "Reversal of " + originalId,
                originalId, meta.idempotencyKey(), meta.initiatedBy());
        try {
            return ledger.post(request, locked.values());
        } catch (DataIntegrityViolationException e) {
            if (isDuplicateReversal(e)) {
                throw ReversalRejectedException.alreadyReversed(originalId);
            }
            throw e;
        }
    }

    private static Posting toPosting(LedgerEntry entry, String currency) {
        return new Posting(entry.getAccountId(), entry.getDirection(), entry.getAmount(currency));
    }

    private static boolean isDuplicateReversal(DataIntegrityViolationException e) {
        return e.getCause() instanceof ConstraintViolationException cve
                && UNIQUE_REVERSAL_CONSTRAINT.equals(cve.getConstraintName());
    }
}
