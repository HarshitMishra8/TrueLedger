package com.trueledger.transfer.api;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import com.trueledger.common.user.Actor;
import com.trueledger.common.user.CurrentUser;
import com.trueledger.idempotency.RequestHasher;
import com.trueledger.idempotency.domain.IdempotencyKey;
import com.trueledger.idempotency.service.IdempotencyService;
import com.trueledger.idempotency.service.IdempotentResponse;
import com.trueledger.ledger.api.TransactionResponse;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.transfer.service.MoneyMovementService;
import com.trueledger.transfer.service.RequestMeta;
import com.trueledger.transfer.service.ReversalService;

import jakarta.validation.Valid;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP layer for deposits, withdrawals and transfers.
 *
 * <p>Every request needs an {@code Idempotency-Key} header (400 IDEMPOTENCY_KEY_INVALID if
 * missing or malformed). A retry with the same key and body gets the original response again
 * (same status, body and Location, plus {@code Idempotent-Replayed: true}) and moves no money.
 * The same key with a different body or endpoint is 422 IDEMPOTENCY_KEY_REUSED.
 *
 * <p>Fresh and replayed responses take the same path: the body is the stored JSON string,
 * so a replay returns what the first response said, even if the account changed since.
 *
 * <p>Authenticated users only; the caller must own the source account (404 otherwise).
 * Reversals are ADMIN-only (403 for customers).
 */
@RestController
public class MoneyMovementController {

    static final String DEPOSIT = "POST /api/v1/deposits";
    static final String WITHDRAWAL = "POST /api/v1/withdrawals";
    static final String TRANSFER = "POST /api/v1/transfers";
    static final String REVERSAL = "POST /api/v1/transactions/{id}/reversals";
    static final String REPLAYED_HEADER = "Idempotent-Replayed";

    private final MoneyMovementService money;
    private final ReversalService reversals;
    private final IdempotencyService idempotency;
    private final CurrentUser currentUser;
    private final JsonMapper json;

    public MoneyMovementController(MoneyMovementService money, ReversalService reversals,
            IdempotencyService idempotency, CurrentUser currentUser, JsonMapper json) {
        this.money = money;
        this.reversals = reversals;
        this.idempotency = idempotency;
        this.currentUser = currentUser;
        this.json = json;
    }

    @PostMapping("/api/v1/deposits")
    public ResponseEntity<String> deposit(
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) String key,
            @Valid @RequestBody DepositRequest request, UriComponentsBuilder uri) {
        Map<String, String> fields = fields("accountId", str(request.accountId()),
                "amount", request.amount(), "description", request.description());
        return run(DEPOSIT, key, fields, uri,
                meta -> money.deposit(request.accountId(), request.amount(), request.description(), meta));
    }

    @PostMapping("/api/v1/withdrawals")
    public ResponseEntity<String> withdraw(
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) String key,
            @Valid @RequestBody WithdrawalRequest request, UriComponentsBuilder uri) {
        Map<String, String> fields = fields("accountId", str(request.accountId()),
                "amount", request.amount(), "description", request.description());
        return run(WITHDRAWAL, key, fields, uri,
                meta -> money.withdraw(request.accountId(), request.amount(), request.description(), meta));
    }

    @PostMapping("/api/v1/transfers")
    public ResponseEntity<String> transfer(
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) String key,
            @Valid @RequestBody TransferRequest request, UriComponentsBuilder uri) {
        Map<String, String> fields = fields("fromAccountId", str(request.fromAccountId()),
                "toAccountId", str(request.toAccountId()), "amount", request.amount(),
                "description", request.description());
        return run(TRANSFER, key, fields, uri, meta -> money.transfer(request.fromAccountId(),
                request.toAccountId(), request.amount(), request.description(), meta));
    }

    /**
     * Reverses a transaction: posts its mirror image as a new REVERSAL transaction (201, Location
     * of the reversal). The body is optional. The transaction id is part of the request hash, so
     * reusing a key for a different transaction is 422 IDEMPOTENCY_KEY_REUSED.
     */
    @PostMapping("/api/v1/transactions/{id}/reversals")
    public ResponseEntity<String> reverse(
            @RequestHeader(name = IdempotencyKey.HEADER, required = false) String key,
            @PathVariable UUID id,
            @Valid @RequestBody(required = false) ReversalRequest request, UriComponentsBuilder uri) {
        String description = request == null ? null : request.description();
        Map<String, String> fields = fields("transactionId", id.toString(), "description", description);
        return run(REVERSAL, key, fields, uri, meta -> reversals.reverse(id, description, meta));
    }

    /**
     * Runs the operation at most once for (user, key). The lambda executes INSIDE the
     * idempotency transaction, so the stored response and the posting commit together.
     */
    private ResponseEntity<String> run(String endpoint, String rawKey, Map<String, String> fields,
            UriComponentsBuilder uri, Function<RequestMeta, PostedTransaction> operation) {
        IdempotencyKey key = new IdempotencyKey(rawKey); // 400 if missing/malformed
        Actor actor = currentUser.get();
        IdempotencyService.Request request = new IdempotencyService.Request(
                actor.userId(), key, endpoint, RequestHasher.hash(endpoint, fields));

        IdempotentResponse response = idempotency.execute(request, () -> {
            PostedTransaction posted = operation.apply(new RequestMeta(actor, key.value()));
            String body = json.writeValueAsString(TransactionResponse.from(posted));
            return IdempotentResponse.fresh(HttpStatus.CREATED.value(), posted.transaction().getId(), body);
        });

        URI location = uri.path("/api/v1/transactions/{id}").buildAndExpand(response.transactionId()).toUri();
        return ResponseEntity.status(response.status())
                .location(location)
                .contentType(MediaType.APPLICATION_JSON)
                .header(REPLAYED_HEADER, String.valueOf(response.replayed()))
                .body(response.jsonBody());
    }

    /** name/value pairs; values may be null (HashMap, unlike Map.of, allows null values). */
    private static Map<String, String> fields(String... nameValuePairs) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < nameValuePairs.length; i += 2) {
            map.put(nameValuePairs[i], nameValuePairs[i + 1]);
        }
        return map;
    }

    private static String str(UUID id) {
        return id == null ? null : id.toString();
    }
}
