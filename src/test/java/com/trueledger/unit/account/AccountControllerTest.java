package com.trueledger.unit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import com.trueledger.common.user.Actor;
import com.trueledger.common.user.CurrentUser;
import com.trueledger.security.config.ProblemAuthHandlers;
import com.trueledger.security.config.SecurityConfig;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import com.trueledger.account.api.AccountController;
import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountNotFoundException;
import com.trueledger.account.domain.AccountNumber;
import com.trueledger.account.domain.UnsupportedCurrencyException;
import com.trueledger.account.service.AccountService;
import com.trueledger.common.config.JacksonConfig;

/**
 * Web-layer slice test: real controller, JSON (de)serialization, Bean Validation and
 * GlobalExceptionHandler; the service is a Mockito mock. No database.
 */
@WebMvcTest(AccountController.class)
// Slice tests do not scan @Configuration classes: import the REAL security rules, so URL
// authorization is tested too. Identity comes from @WithMockUser; CurrentUser is a mock.
@Import({JacksonConfig.class, SecurityConfig.class, ProblemAuthHandlers.class})
@WithMockUser(roles = "CUSTOMER")
class AccountControllerTest {

    private static final UUID USER = UUID.fromString("0193a5b2-7c00-7000-8000-0000000000ff");

    private static final UUID ID = UUID.fromString("0193a5b2-7c00-7000-8000-000000000001");
    private static final Instant NOW = Instant.parse("2026-12-07T10:15:30.123456Z");

    @Autowired
    MockMvcTester mvc;

    @MockitoBean
    AccountService accountService;

    @MockitoBean
    CurrentUser currentUser;

    @org.junit.jupiter.api.BeforeEach
    void caller() {
        given(currentUser.get()).willReturn(Actor.customer(USER));
    }

    // ------------------------------------------------------------------ happy paths

    @Test
    void openAccountReturns201WithLocationAndBody() {
        given(accountService.openCustomerAccount(USER, "INR")).willReturn(account(0));

        MvcTestResult result = postJson("{\"currency\":\"INR\"}");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).headers().hasValue("Location", "http://localhost/api/v1/accounts/" + ID);
        assertThat(result).bodyJson().isStrictlyEqualTo("""
                {
                  "id": "0193a5b2-7c00-7000-8000-000000000001",
                  "accountNumber": "TL00000000018",
                  "type": "LIABILITY",
                  "currency": "INR",
                  "status": "ACTIVE",
                  "overdraftAllowed": false,
                  "createdAt": "2026-12-07T10:15:30.123456Z"
                }""");
    }

    @Test
    void getAccountReturnsTheAccount() {
        given(accountService.getAccount(ID, Actor.customer(USER))).willReturn(account(0));

        assertThat(mvc.get().uri("/api/v1/accounts/{id}", ID))
                .hasStatusOk()
                .bodyJson().extractingPath("$.accountNumber").isEqualTo("TL00000000018");
    }

    @Test
    void balanceIsAStringWithTwoDecimals() {
        given(accountService.getAccount(ID, Actor.customer(USER))).willReturn(account(125_050));

        assertThat(mvc.get().uri("/api/v1/accounts/{id}/balance", ID))
                .hasStatusOk()
                .bodyJson().isStrictlyEqualTo("""
                        {"accountId": "0193a5b2-7c00-7000-8000-000000000001", "currency": "INR", "balance": "1250.50"}""");
    }

    @Test
    void smallAndZeroBalancesKeepTwoDecimals() {
        given(accountService.getAccount(ID, Actor.customer(USER))).willReturn(account(5), account(0));

        assertThat(mvc.get().uri("/api/v1/accounts/{id}/balance", ID))
                .bodyJson().extractingPath("$.balance").isEqualTo("0.05");
        assertThat(mvc.get().uri("/api/v1/accounts/{id}/balance", ID))
                .bodyJson().extractingPath("$.balance").isEqualTo("0.00");
    }

    // ------------------------------------------------------------------ 400 validation

    @Test
    void missingCurrencyIs400ValidationFailedWithFieldDetails() {
        MvcTestResult result = postJson("{}");

        assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("currency");
        assertThat(result).bodyJson().extractingPath("$.errors[0].message").isEqualTo("is required");
    }

    @Test
    void badlyShapedCurrencyIs400NotA422() {
        MvcTestResult result = postJson("{\"currency\":\"inr\"}");

        assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.errors[0].message")
                .isEqualTo("must be a 3-letter uppercase ISO 4217 code");
    }

    @Test
    void invalidJsonIs400MalformedRequestWithoutParserInternals() {
        MvcTestResult result = postJson("{\"currency\": ");

        assertProblem(result, HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("Request body is missing or is not valid JSON");
    }

    @Test
    void missingBodyIs400MalformedRequest() {
        assertProblem(postJson(""), HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    }

    @Test
    void numberOrBooleanInsteadOfStringIsRejectedNotCoerced() {
        // JacksonConfig: no silent 123 -> "123" coercion (M5 decision, protects amounts).
        for (String value : new String[] {"123", "12.5", "true"}) {
            MvcTestResult result = postJson("{\"currency\": " + value + "}");
            assertProblem(result, HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
            assertThat(result).bodyJson().extractingPath("$.detail")
                    .isEqualTo("Field 'currency' is missing a valid value or has the wrong JSON type");
        }
    }

    @Test
    void objectInsteadOfStringIs400MalformedRequest() {
        assertProblem(postJson("{\"currency\": {\"code\": \"INR\"}}"), HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST");
    }

    @Test
    void invalidUuidInPathIs400AndDoesNotEchoTheInput() {
        MvcTestResult result = mvc.get().uri("/api/v1/accounts/<script>x").exchange();

        assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Parameter 'id' has an invalid format");
    }

    // ------------------------------------------------------------------ 404 / 422

    @Test
    void unknownAccountIs404AccountNotFound() {
        given(accountService.getAccount(ID, Actor.customer(USER))).willThrow(new AccountNotFoundException(ID));

        MvcTestResult result = mvc.get().uri("/api/v1/accounts/{id}", ID).exchange();

        assertProblem(result, HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
        assertThat(result).bodyJson().extractingPath("$.instance").isEqualTo("/api/v1/accounts/" + ID);
        assertThat(result).bodyJson().extractingPath("$.title").isEqualTo("Account not found");
    }

    @Test
    void unsupportedCurrencyIs422() {
        given(accountService.openCustomerAccount(USER, "USD")).willThrow(new UnsupportedCurrencyException("USD"));

        assertProblem(postJson("{\"currency\":\"USD\"}"), HttpStatus.UNPROCESSABLE_CONTENT, "UNSUPPORTED_CURRENCY");
    }

    // ------------------------------------------------------------------ framework errors

    @Test
    void unknownUrlIs404ResourceNotFound() {
        assertProblem(mvc.get().uri("/api/v1/nope").exchange(), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
    }

    @Test
    void wrongMethodIs405() {
        assertProblem(mvc.delete().uri("/api/v1/accounts/{id}", ID).exchange(),
                HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED");
    }

    @Test
    void wrongContentTypeIs415() {
        MvcTestResult result = mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.TEXT_PLAIN).content("currency=INR").exchange();

        assertProblem(result, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE");
    }

    // ------------------------------------------------------------------ 500 never leaks

    @Test
    void unexpectedErrorIs500WithoutInternals() {
        given(accountService.getAccount(ID, Actor.customer(USER)))
                .willThrow(new IllegalStateException("ERROR: relation \"accounts\" SELECT * FROM secret_table"));

        MvcTestResult result = mvc.get().uri("/api/v1/accounts/{id}", ID).exchange();

        assertProblem(result, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
        assertThat(result).bodyText()
                .doesNotContain("SELECT", "secret_table", "IllegalStateException", "at com.");
    }

    // ------------------------------------------------------------------ helpers

    private MvcTestResult postJson(String body) {
        return mvc.post().uri("/api/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
        assertThat(result).hasStatus(status);
        assertThat(result).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status.value());
    }

    /** An account as the service would return it after persisting (id set by Hibernate). */
    private static Account account(long balancePaise) {
        Account account = Account.openCustomerAccount(USER, AccountNumber.fromSequence(1), "INR", NOW);
        ReflectionTestUtils.setField(account, "id", ID);
        ReflectionTestUtils.setField(account, "balance", balancePaise);
        return account;
    }
}
