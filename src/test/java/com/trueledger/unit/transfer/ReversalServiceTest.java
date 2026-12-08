package com.trueledger.unit.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import com.trueledger.account.domain.Account;
import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.error.ForbiddenException;
import com.trueledger.common.money.Money;
import com.trueledger.common.user.Actor;
import com.trueledger.ledger.domain.AppliedPosting;
import com.trueledger.ledger.domain.LedgerEntry;
import com.trueledger.ledger.domain.LedgerTransaction;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.ledger.repository.LedgerEntryRepository;
import com.trueledger.ledger.repository.LedgerTransactionRepository;
import com.trueledger.ledger.service.LedgerService;
import com.trueledger.support.TestAccounts;
import com.trueledger.transfer.lock.AccountLocker;
import com.trueledger.transfer.service.RequestMeta;
import com.trueledger.transfer.service.ReversalService;

/**
 * Paths of ReversalService that real requests cannot reach deterministically:
 * the service's own privilege check (the URL rule stops customers first), and the
 * UNIQUE(reverses_transaction_id) backstop (the after-lock check wins every real race).
 */
class ReversalServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private static final UUID ORIGINAL = UUID.randomUUID();

    private final LedgerTransactionRepository transactions = mock(LedgerTransactionRepository.class);
    private final LedgerEntryRepository entries = mock(LedgerEntryRepository.class);
    private final AccountLocker locker = mock(AccountLocker.class);
    private final LedgerService ledger = mock(LedgerService.class);
    private final ReversalService service = new ReversalService(transactions, entries, locker, ledger);

    @BeforeEach
    void anOriginalDeposit() {
        Account cash = TestAccounts.systemCash(50_000);
        Account riya = TestAccounts.customer(50_000);
        LedgerTransaction deposit = LedgerTransaction.create(TransactionType.DEPOSIT, "INR", null, null, null, null, NOW);
        ReflectionTestUtils.setField(deposit, "id", ORIGINAL);
        Money amount = Money.of(50_000, "INR");
        given(transactions.findById(ORIGINAL)).willReturn(Optional.of(deposit));
        given(entries.findByTransactionIdOrderByIdAsc(ORIGINAL)).willReturn(List.of(
                LedgerEntry.of(ORIGINAL, new AppliedPosting(Posting.debit(cash.getId(), amount), amount), NOW),
                LedgerEntry.of(ORIGINAL, new AppliedPosting(Posting.credit(riya.getId(), amount), amount), NOW)));
        given(locker.lockAll(any())).willReturn(Map.of(cash.getId(), cash, riya.getId(), riya));
        given(transactions.existsByReversesTransactionId(ORIGINAL)).willReturn(false);
    }

    @Test
    void customerIsRefusedBeforeAnythingIsReadOrLocked() {
        RequestMeta customer = new RequestMeta(Actor.customer(UUID.randomUUID()), "k");

        assertThatThrownBy(() -> service.reverse(ORIGINAL, null, customer)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(transactions, entries, locker, ledger);
    }

    @Test
    void uniqueReversalViolationFromTheDatabaseIsReportedAsAlreadyReversed() {
        given(ledger.post(any(), any())).willThrow(violation("uq_ledger_transactions_reverses"));

        assertThatThrownBy(() -> service.reverse(ORIGINAL, null, RequestMeta.system()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.TRANSACTION_ALREADY_REVERSED);
    }

    @Test
    void anyOtherConstraintViolationIsNotDisguisedAs409() {
        DataIntegrityViolationException other = violation("ledger_entries_account_id_fkey");
        given(ledger.post(any(), any())).willThrow(other);

        assertThatThrownBy(() -> service.reverse(ORIGINAL, null, RequestMeta.system())).isSameAs(other);
    }

    @Test
    void defaultDescriptionNamesTheOriginal() {
        given(ledger.post(any(), any())).willAnswer(inv -> {
            com.trueledger.ledger.service.PostingRequest request = inv.getArgument(0);
            assertThat(request.description()).isEqualTo("Reversal of " + ORIGINAL);
            assertThat(request.reversesTransactionId()).isEqualTo(ORIGINAL);
            return null;
        });

        service.reverse(ORIGINAL, null, RequestMeta.system());
    }

    private static DataIntegrityViolationException violation(String constraint) {
        return new DataIntegrityViolationException("constraint " + constraint,
                new ConstraintViolationException("violation", new SQLException("dup", "23505"), constraint));
    }
}
