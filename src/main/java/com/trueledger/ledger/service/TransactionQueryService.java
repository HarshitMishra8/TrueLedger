package com.trueledger.ledger.service;

import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountAccess;
import com.trueledger.common.user.Actor;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.account.domain.AccountNotFoundException;
import com.trueledger.account.repository.AccountRepository;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.TransactionNotFoundException;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;
import com.trueledger.ledger.repository.StatementLine;

/**
 * Read side of the ledger: a single transaction, and an account's statement.
 * Customers see a transaction only if it touches one of their accounts, and only their own
 * statements; anything else is a 404 (indistinguishable from "does not exist").
 */
@Service
public class TransactionQueryService {

    private final LedgerTransactionRepository transactions;
    private final LedgerEntryRepository entries;
    private final AccountRepository accounts;

    public TransactionQueryService(LedgerTransactionRepository transactions, LedgerEntryRepository entries,
            AccountRepository accounts) {
        this.transactions = transactions;
        this.entries = entries;
        this.accounts = accounts;
    }

    @Transactional(readOnly = true)
    public PostedTransaction getTransaction(UUID transactionId, Actor actor) {
        LedgerTransaction txn = transactions.findById(transactionId)
                .orElseThrow(() -> new TransactionNotFoundException(transactionId));
        List<LedgerEntry> lines = entries.findByTransactionIdOrderByIdAsc(transactionId);
        if (!actor.isPrivileged()) {
            List<UUID> touched = lines.stream().map(LedgerEntry::getAccountId).distinct().toList();
            if (!accounts.existsByIdInAndOwnerUserId(touched, actor.userId())) {
                throw new TransactionNotFoundException(transactionId);
            }
        }
        return new PostedTransaction(txn, lines);
    }

    /**
     * Newest-first page of an account's entries.
     *
     * @param before cursor from the previous page's {@code nextCursor}, or null for the first page
     * @param limit  page size (the controller enforces 1..100)
     */
    @Transactional(readOnly = true)
    public StatementPage getStatement(UUID accountId, Long before, int limit, Actor actor) {
        Account account = accounts.findById(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        AccountAccess.requireAccessible(account, actor);

        // Fetch one extra row: if it exists there is another page, and we avoid a COUNT(*).
        List<StatementLine> rows = entries.findStatement(accountId, before, Limit.of(limit + 1));
        boolean hasMore = rows.size() > limit;
        List<StatementLine> page = hasMore ? rows.subList(0, limit) : rows;
        Long nextCursor = hasMore ? page.getLast().entryId() : null;

        return new StatementPage(account.getCurrency(), page, nextCursor);
    }
}
