package com.trueledger.account.api;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import com.trueledger.account.domain.Account;
import com.trueledger.account.service.AccountService;

import jakarta.validation.Valid;

/**
 * HTTP layer for accounts: parses requests, calls the service, maps results to DTOs.
 * No business logic and no transactions here. Errors are handled by GlobalExceptionHandler.
 *
 * <p>Until M10 (authentication) these endpoints are open and any account can be read.
 */
@RestController
@RequestMapping("/api/v1/accounts")
public class AccountController {

    private final AccountService accountService;

    public AccountController(AccountService accountService) {
        this.accountService = accountService;
    }

    /** Opens a customer account. 201 Created + Location header pointing at the new account. */
    @PostMapping
    public ResponseEntity<AccountResponse> openAccount(
            @Valid @RequestBody CreateAccountRequest request, UriComponentsBuilder uriBuilder) {
        Account account = accountService.openCustomerAccount(request.currency());
        URI location = uriBuilder.path("/api/v1/accounts/{id}").buildAndExpand(account.getId()).toUri();
        return ResponseEntity.created(location).body(AccountResponse.from(account));
    }

    @GetMapping("/{id}")
    public AccountResponse getAccount(@PathVariable UUID id) {
        return AccountResponse.from(accountService.getAccount(id));
    }

    @GetMapping("/{id}/balance")
    public BalanceResponse getBalance(@PathVariable UUID id) {
        return BalanceResponse.from(accountService.getAccount(id));
    }
}
