package com.trueledger.ledger.service;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;

/**
 * Everything needed to record one ledger transaction. Built by the money-movement services
 * (deposit, withdrawal, transfer, reversal), never directly from client input.
 *
 * @param reversesTransactionId only for REVERSAL
 * @param idempotencyKey        the client's Idempotency-Key (M7), may be null until then
 * @param initiatedBy           the acting user (M10), may be null until then
 */
public record PostingRequest(
        TransactionType type,
        List<Posting> postings,
        String description,
        UUID reversesTransactionId,
        String idempotencyKey,
        UUID initiatedBy) {

    public PostingRequest {
        Objects.requireNonNull(type, "type");
        postings = List.copyOf(Objects.requireNonNull(postings, "postings")); // defensive, immutable copy
    }

    /** Convenience for the common case: no reversal link, no key, no user yet. */
    public static PostingRequest of(TransactionType type, String description, Posting... postings) {
        return new PostingRequest(type, List.of(postings), description, null, null, null);
    }
}
