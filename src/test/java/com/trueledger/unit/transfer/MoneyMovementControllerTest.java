package com.trueledger.unit.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import com.trueledger.common.user.Actor;
import com.trueledger.security.config.ProblemAuthHandlers;
import com.trueledger.security.config.SecurityConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.trueledger.account.domain.InsufficientFundsException;
import com.trueledger.common.config.JacksonConfig;
import com.trueledger.common.user.CurrentUser;
import com.trueledger.idempotency.service.IdempotencyService;
import com.trueledger.transfer.domain.ReversalRejectedException;
import com.trueledger.transfer.service.ReversalService;
import com.trueledger.idempotency.service.IdempotentResponse;
import com.trueledger.common.money.InvalidAmountException;
import com.trueledger.common.money.Money;
import com.trueledger.ledger.api.TransactionController;
import com.trueledger.ledger.domain.AppliedPosting;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionNotFoundException;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.service.PostedTransaction;
import com.trueledger.ledger.service.TransactionQueryService;
import com.trueledger.transfer.api.MoneyMovementController;
import com.trueledger.transfer.domain.MoneyMovementRejectedException;
import com.trueledger.transfer.service.MoneyMovementService;

/** Web slice for the money-movement and ledger read endpoints. Services are mocks. */
@WebMvcTest({MoneyMovementController.class, TransactionController.class})
@Import({JacksonConfig.class, SecurityConfig.class, ProblemAuthHandlers.class})
@WithMockUser(roles = "CUSTOMER") // reversal tests override with ADMIN
class MoneyMovementControllerTest {

    private static final UUID TXN = UUID.fromString("0193a5b2-7c00-7000-8000-0000000000aa");
    private static final UUID CASH = UUID.fromString("0193a5b2-7c00-7000-8000-000000000001");
    private static final UUID RIYA = UUID.fromString("0193a5b2-7c00-7000-8000-000000000002");
    private static final UUID ARJUN = UUID.fromString("0193a5b2-7c00-7000-8000-000000000003");
    private static final Instant NOW = Instant.parse("2026-12-07T10:15:30.123456Z");

    @Autowired MockMvcTester mvc;
    @MockitoBean MoneyMovementService service;
    @MockitoBean ReversalService reversals;
    @MockitoBean TransactionQueryService queries;
    @MockitoBean IdempotencyService idempotency;
    @MockitoBean CurrentUser currentUser;

    private static final UUID USER = UUID.fromString("0193a5b2-7c00-7000-8000-0000000000ff");

    /**
     * The real IdempotencyService needs a database (covered by IdempotencyIT). Here it simply
     * runs the work, like a first-time request, so the controller's own logic is tested.
     */
    @BeforeEach
    void idempotencyRunsTheWorkOnce() {
        given(currentUser.get()).willReturn(Actor.customer(USER));
        given(idempotency.execute(any(), any())).willAnswer(inv -> {
            Supplier<IdempotentResponse> work = inv.getArgument(1);
            return work.get();
        });
    }

    // ------------------------------------------------------------------ happy path

    @Test
    void depositReturns201WithLocationAndNoBalancesInTheBody() {
        given(service.deposit(eq(RIYA), eq("500.00"), eq("Salary"), any())).willReturn(deposit(50_000));

        MvcTestResult result = post("/api/v1/deposits",
                "{\"accountId\":\"" + RIYA + "\",\"amount\":\"500.00\",\"description\":\"Salary\"}");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).headers().hasValue("Location", "http://localhost/api/v1/transactions/" + TXN);
        assertThat(result).bodyJson().isStrictlyEqualTo("""
                {
                  "id": "0193a5b2-7c00-7000-8000-0000000000aa",
                  "type": "DEPOSIT",
                  "currency": "INR",
                  "amount": "500.00",
                  "description": "Salary",
                  "reversesTransactionId": null,
                  "createdAt": "2026-12-07T10:15:30.123456Z",
                  "entries": [
                    {"accountId": "0193a5b2-7c00-7000-8000-000000000001", "direction": "DEBIT",  "amount": "500.00"},
                    {"accountId": "0193a5b2-7c00-7000-8000-000000000002", "direction": "CREDIT", "amount": "500.00"}
                  ]
                }""");
    }

    @Test
    void transferAndWithdrawalAreWired() {
        given(service.transfer(eq(RIYA), eq(ARJUN), eq("1.50"), isNull(), any())).willReturn(deposit(150));
        given(service.withdraw(eq(RIYA), eq("1.50"), isNull(), any())).willReturn(deposit(150));

        assertThat(post("/api/v1/transfers",
                "{\"fromAccountId\":\"" + RIYA + "\",\"toAccountId\":\"" + ARJUN + "\",\"amount\":\"1.50\"}"))
                .hasStatus(HttpStatus.CREATED);
        assertThat(post("/api/v1/withdrawals", "{\"accountId\":\"" + RIYA + "\",\"amount\":\"1.50\"}"))
                .hasStatus(HttpStatus.CREATED);
    }

    // ------------------------------------------------------------------ request shape (400)

    @Test
    void amountAsJsonNumberIsRejectedBeforeReachingTheService() {
        for (String amount : new String[] {"500", "500.5", "0.30000000000000004"}) {
            MvcTestResult result = post("/api/v1/deposits", "{\"accountId\":\"" + RIYA + "\",\"amount\":" + amount + "}");

            assertProblem(result, HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
            assertThat(result).bodyJson().extractingPath("$.detail")
                    .isEqualTo("Field 'amount' is missing a valid value or has the wrong JSON type");
        }
        verifyNoInteractions(service);
    }

    @Test
    void missingTransferFieldsAreListed() {
        MvcTestResult result = post("/api/v1/transfers", "{}");

        assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[*].field")
                .asArray().containsExactly("amount", "fromAccountId", "toAccountId");
        verifyNoInteractions(service);
    }

    @Test
    void descriptionLongerThan500IsRejected() {
        MvcTestResult result = post("/api/v1/deposits",
                "{\"accountId\":\"" + RIYA + "\",\"amount\":\"1.00\",\"description\":\"" + "x".repeat(501) + "\"}");

        assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("description");
    }

    @Test
    void malformedAccountIdNamesTheFieldWithoutEchoingIt() {
        MvcTestResult result = post("/api/v1/deposits", "{\"accountId\":\"<script>\",\"amount\":\"1.00\"}");

        assertProblem(result, HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
        assertThat(result).bodyText().doesNotContain("<script>");
        assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("'accountId'");
    }

    // ------------------------------------------------------------------ Idempotency-Key header

    @Test
    void missingOrMalformedIdempotencyKeyIs400AndNothingRuns() {
        String body = "{\"accountId\":\"" + RIYA + "\",\"amount\":\"1.00\"}";

        MvcTestResult missing = mvc.post().uri("/api/v1/deposits")
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
        assertProblem(missing, HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_INVALID");
        assertThat(missing).bodyJson().extractingPath("$.detail").asString().contains("required");

        for (String bad : new String[] {"", "has space", "k".repeat(256)}) {
            assertProblem(mvc.post().uri("/api/v1/withdrawals").header("Idempotency-Key", bad)
                    .contentType(MediaType.APPLICATION_JSON).content(body).exchange(),
                    HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_INVALID");
        }
        verifyNoInteractions(service, idempotency);
    }

    @Test
    void freshResponseSaysNotReplayed() {
        given(service.deposit(any(), any(), any(), any())).willReturn(deposit(100));

        assertThat(post("/api/v1/deposits", "{\"accountId\":\"" + RIYA + "\",\"amount\":\"1.00\"}"))
                .hasStatus(HttpStatus.CREATED)
                .headers().hasValue("Idempotent-Replayed", "false");
    }

    @Test
    void storedResponseIsReturnedAsIsOnReplay() {
        String stored = "{\"id\": \"" + TXN + "\", \"amount\": \"500.00\"}";
        // willReturn(..).given(mock) form: does not invoke the already-stubbed mock while re-stubbing
        willReturn(new IdempotentResponse(201, TXN, stored, true)).given(idempotency).execute(any(), any());

        MvcTestResult replay = post("/api/v1/deposits", "{\"accountId\":\"" + RIYA + "\",\"amount\":\"500.00\"}");

        assertThat(replay).hasStatus(HttpStatus.CREATED);
        assertThat(replay).headers().hasValue("Idempotent-Replayed", "true")
                .hasValue("Location", "http://localhost/api/v1/transactions/" + TXN);
        assertThat(replay).bodyJson().isStrictlyEqualTo(stored);
        verifyNoInteractions(service); // replay never re-runs the operation
    }

    @Test
    void keyReusedForADifferentRequestIs422() {
        willThrow(new com.trueledger.idempotency.service.IdempotencyKeyReusedException())
                .given(idempotency).execute(any(), any());

        assertProblem(post("/api/v1/deposits", "{\"accountId\":\"" + RIYA + "\",\"amount\":\"9.00\"}"),
                HttpStatus.UNPROCESSABLE_CONTENT, "IDEMPOTENCY_KEY_REUSED");
    }

    // ------------------------------------------------------------------ service outcomes

    @Test
    void serviceErrorsMapToStableCodes() {
        given(service.deposit(any(), any(), any(), any()))
                .willThrow(new InvalidAmountException("Amount must have at most 2 decimal places"))
                .willThrow(MoneyMovementRejectedException.amountLimitExceeded(Money.of(100_000_000L, "INR")))
                .willThrow(MoneyMovementRejectedException.accountNotActive(RIYA))
                .willThrow(MoneyMovementRejectedException.accountNotEligible(CASH));
        given(service.withdraw(any(), any(), any(), any())).willThrow(new InsufficientFundsException(RIYA));
        given(service.transfer(any(), any(), any(), any(), any())).willThrow(MoneyMovementRejectedException.sameAccount());

        String deposit = "{\"accountId\":\"" + RIYA + "\",\"amount\":\"1.00\"}";
        assertProblem(post("/api/v1/deposits", deposit), HttpStatus.BAD_REQUEST, "INVALID_AMOUNT");
        assertProblem(post("/api/v1/deposits", deposit), HttpStatus.UNPROCESSABLE_CONTENT, "AMOUNT_LIMIT_EXCEEDED");
        assertProblem(post("/api/v1/deposits", deposit), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ACTIVE");
        assertProblem(post("/api/v1/deposits", deposit), HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_ELIGIBLE");
        assertProblem(post("/api/v1/withdrawals", deposit), HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS");
        assertProblem(post("/api/v1/transfers",
                "{\"fromAccountId\":\"" + RIYA + "\",\"toAccountId\":\"" + RIYA + "\",\"amount\":\"1.00\"}"),
                HttpStatus.UNPROCESSABLE_CONTENT, "SAME_ACCOUNT_TRANSFER");
    }

    @Test
    void lockTimeoutsAndDeadlocksBecome409WithoutInternals() {
        given(service.transfer(any(), any(), any(), any(), any()))
                .willThrow(new org.springframework.dao.CannotAcquireLockException(
                        "could not execute statement [ERROR: deadlock detected] [update accounts set balance=?]"))
                .willThrow(new org.springframework.dao.PessimisticLockingFailureException(
                        "ERROR: canceling statement due to lock timeout"));
        String body = "{\"fromAccountId\":\"" + RIYA + "\",\"toAccountId\":\"" + ARJUN + "\",\"amount\":\"1.00\"}";

        for (int i = 0; i < 2; i++) {
            MvcTestResult result = post("/api/v1/transfers", body);
            assertProblem(result, HttpStatus.CONFLICT, "CONCURRENCY_CONFLICT");
            assertThat(result).bodyText().doesNotContain("deadlock", "update accounts", "lock timeout");
        }
    }

    // ------------------------------------------------------------------ reversals

    @Test
    @WithMockUser(roles = "ADMIN")
    void reversalWorksWithoutABodyAndPointsToTheNewTransaction() {
        UUID original = UUID.randomUUID();
        given(reversals.reverse(eq(original), isNull(), any())).willReturn(deposit(100));

        MvcTestResult result = mvc.post().uri("/api/v1/transactions/{id}/reversals", original)
                .header("Idempotency-Key", "rev-1").exchange();

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).headers().hasValue("Location", "http://localhost/api/v1/transactions/" + TXN);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void reversalPassesTheDescriptionAndRequiresAKey() {
        UUID original = UUID.randomUUID();
        given(reversals.reverse(eq(original), eq("Wrong account"), any())).willReturn(deposit(100));

        assertThat(post("/api/v1/transactions/" + original + "/reversals", "{\"description\":\"Wrong account\"}"))
                .hasStatus(HttpStatus.CREATED);
        assertProblem(mvc.post().uri("/api/v1/transactions/{id}/reversals", original).exchange(),
                HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_INVALID");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void reversalErrorsMapToStableCodes() {
        UUID original = UUID.randomUUID();
        given(reversals.reverse(eq(original), any(), any()))
                .willThrow(ReversalRejectedException.alreadyReversed(original))
                .willThrow(ReversalRejectedException.notReversible(original))
                .willThrow(new TransactionNotFoundException(original))
                .willThrow(new InsufficientFundsException(RIYA));
        String uri = "/api/v1/transactions/" + original + "/reversals";

        assertProblem(post(uri, "{}"), HttpStatus.CONFLICT, "TRANSACTION_ALREADY_REVERSED");
        assertProblem(post(uri, "{}"), HttpStatus.UNPROCESSABLE_CONTENT, "TRANSACTION_NOT_REVERSIBLE");
        assertProblem(post(uri, "{}"), HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND");
        assertProblem(post(uri, "{}"), HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS");
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void reversalOfAMalformedIdIs400() {
        assertProblem(post("/api/v1/transactions/not-a-uuid/reversals", "{}"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        verifyNoInteractions(reversals);
    }

    // ------------------------------------------------------------------ read endpoints

    @Test
    void unknownTransactionIs404() {
        given(queries.getTransaction(eq(TXN), any())).willThrow(new TransactionNotFoundException(TXN));

        assertProblem(mvc.get().uri("/api/v1/transactions/{id}", TXN).exchange(),
                HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND");
    }

    @Test
    void statementPageSizeAndCursorAreValidatedAs400NotA500() {
        for (String query : new String[] {"limit=0", "limit=101", "before=0", "before=-5"}) {
            MvcTestResult result = mvc.get().uri("/api/v1/accounts/" + RIYA + "/transactions?" + query).exchange();
            assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        }
        assertProblem(mvc.get().uri("/api/v1/accounts/" + RIYA + "/transactions?before=abc").exchange(),
                HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        verifyNoInteractions(queries);
    }

    @Test
    void statementLimitErrorNamesTheParameter() {
        MvcTestResult result = mvc.get().uri("/api/v1/accounts/" + RIYA + "/transactions?limit=500").exchange();

        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("limit");
        assertThat(result).bodyJson().extractingPath("$.errors[0].message").asString().contains("100");
    }

    @Test
    void statementUsesDefaultPageSizeOf20() {
        given(queries.getStatement(any(), any(), anyInt(), any()))
                .willReturn(new com.trueledger.ledger.service.StatementPage("INR", List.of(), null));

        assertThat(mvc.get().uri("/api/v1/accounts/" + RIYA + "/transactions")).hasStatusOk()
                .bodyJson().extractingPath("$.nextCursor").isNull();
        org.mockito.Mockito.verify(queries).getStatement(eq(RIYA), isNull(), eq(20), any());
    }

    // ------------------------------------------------------------------ helpers

    private MvcTestResult post(String uri, String json) {
        return mvc.post().uri(uri).header("Idempotency-Key", "test-key-1")
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
    }

    /** A posted DEPOSIT of the given paise: DEBIT cash, CREDIT Riya. */
    private static PostedTransaction deposit(long paise) {
        LedgerTransaction txn = LedgerTransaction.create(TransactionType.DEPOSIT, "INR", null, null, null, "Salary", NOW);
        ReflectionTestUtils.setField(txn, "id", TXN);
        Money amount = Money.of(paise, "INR");
        LedgerEntry debit = LedgerEntry.of(TXN, new AppliedPosting(Posting.debit(CASH, amount), amount), NOW);
        LedgerEntry credit = LedgerEntry.of(TXN, new AppliedPosting(Posting.credit(RIYA, amount), amount), NOW);
        return new PostedTransaction(txn, List.of(debit, credit));
    }
}
