package com.trueledger.ledger.api;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.trueledger.common.user.CurrentUser;
import com.trueledger.ledger.service.TransactionQueryService;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Read endpoints for the ledger. Customers see only their own accounts' data (404 otherwise).
 *
 * <p>No {@code @Validated} on purpose: Spring MVC (6.1+) validates the {@code @Min/@Max}
 * parameters itself and raises HandlerMethodValidationException (400 VALIDATION_FAILED).
 * {@code @Validated} would switch to AOP validation, which throws ConstraintViolationException
 * instead, and that would surface as a 500.
 */
@RestController
public class TransactionController {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;

    private final TransactionQueryService queries;
    private final CurrentUser currentUser;

    public TransactionController(TransactionQueryService queries, CurrentUser currentUser) {
        this.queries = queries;
        this.currentUser = currentUser;
    }

    @GetMapping("/api/v1/transactions/{id}")
    public TransactionResponse getTransaction(@PathVariable UUID id) {
        return TransactionResponse.from(queries.getTransaction(id, currentUser.get()));
    }

    /**
     * Account statement with keyset pagination: {@code ?limit=20}, then {@code ?before=<nextCursor>}.
     */
    @GetMapping("/api/v1/accounts/{id}/transactions")
    public StatementResponse getStatement(
            @PathVariable UUID id,
            @RequestParam(required = false) @Min(1) Long before,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int limit) {
        return StatementResponse.from(id, queries.getStatement(id, before, limit, currentUser.get()));
    }
}
