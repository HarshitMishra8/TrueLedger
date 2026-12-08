package com.trueledger.transfer.service;

import java.util.Objects;
import java.util.UUID;

import com.trueledger.common.user.Actor;

/**
 * Who asked for a money movement, and with which Idempotency-Key.
 *
 * @param actor          required: a missing identity fails closed (NullPointerException), it never
 *                       silently means "allowed"
 * @param idempotencyKey the client's key; null for in-process calls that do not go through HTTP
 */
public record RequestMeta(Actor actor, String idempotencyKey) {

    public RequestMeta {
        Objects.requireNonNull(actor, "actor");
    }

    /** Trusted in-process call (no HTTP request, no user, no key). */
    public static RequestMeta system() {
        return new RequestMeta(Actor.SYSTEM, null);
    }

    /** Stored in ledger_transactions.initiated_by; null for SYSTEM. */
    public UUID initiatedBy() {
        return actor.userId();
    }
}
