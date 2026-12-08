package com.trueledger.unit.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountStatus;
import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.money.Money;
import com.trueledger.ledger.domain.EntryDirection;
import com.trueledger.ledger.domain.Posting;
import com.trueledger.ledger.domain.TransactionType;
import com.trueledger.transfer.domain.ReversalRejectedException;
import com.trueledger.transfer.domain.ReversalRules;

class ReversalRulesTest {

    private static final UUID CASH = UUID.randomUUID();
    private static final UUID RIYA = UUID.randomUUID();
    private static final UUID ARJUN = UUID.randomUUID();
    private static final UUID TXN = UUID.randomUUID();

    private static Money inr(long paise) {
        return Money.of(paise, "INR");
    }

    @Test
    void mirrorFlipsEveryDirectionAndKeepsAccountsAndAmounts() {
        List<Posting> deposit = List.of(Posting.debit(CASH, inr(50_000)), Posting.credit(RIYA, inr(50_000)));

        assertThat(ReversalRules.mirror(deposit)).containsExactly(
                Posting.credit(CASH, inr(50_000)),
                Posting.debit(RIYA, inr(50_000)));
    }

    @Test
    void originalPlusMirrorNetsToZeroPerAccountAndMirrorIsBalanced() {
        List<Posting> multiLine = List.of(
                Posting.debit(RIYA, inr(1_000)),
                Posting.credit(ARJUN, inr(700)),
                Posting.credit(CASH, inr(300)));

        List<Posting> mirror = ReversalRules.mirror(multiLine);

        assertThat(signedSum(mirror, EntryDirection.DEBIT)).isEqualTo(signedSum(mirror, EntryDirection.CREDIT));
        for (UUID account : List.of(RIYA, ARJUN, CASH)) {
            long net = net(multiLine, account) + net(mirror, account);
            assertThat(net).as("net effect on %s", account).isZero();
        }
    }

    @Test
    void mirrorOfMirrorIsTheOriginal() {
        List<Posting> transfer = List.of(Posting.debit(RIYA, inr(123)), Posting.credit(ARJUN, inr(123)));

        assertThat(ReversalRules.mirror(ReversalRules.mirror(transfer))).isEqualTo(transfer);
    }

    @Test
    void emptyTransactionIsABug() {
        assertThatThrownBy(() -> ReversalRules.mirror(List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aReversalCannotBeReversed() {
        assertThatThrownBy(() -> ReversalRules.requireReversibleType(TXN, TransactionType.REVERSAL))
                .isInstanceOf(ReversalRejectedException.class)
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.TRANSACTION_NOT_REVERSIBLE);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = "REVERSAL", mode = EnumSource.Mode.EXCLUDE)
    void businessTransactionsAreReversible(TransactionType type) {
        assertThatCode(() -> ReversalRules.requireReversibleType(TXN, type)).doesNotThrowAnyException();
    }

    @Test
    void closedAccountsAreRejected() {
        assertThatThrownBy(() -> ReversalRules.requireNotClosed(account(AccountStatus.CLOSED)))
                .extracting(e -> ((ApiException) e).errorCode()).isEqualTo(ErrorCode.ACCOUNT_NOT_ACTIVE);
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
    void activeAndFrozenAccountsAreAllowed(AccountStatus status) {
        assertThatCode(() -> ReversalRules.requireNotClosed(account(status))).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------------ helpers

    private static Account account(AccountStatus status) {
        Account account = mock(Account.class);
        given(account.getStatus()).willReturn(status);
        given(account.getId()).willReturn(RIYA);
        return account;
    }

    private static long signedSum(List<Posting> postings, EntryDirection direction) {
        return postings.stream().filter(p -> p.direction() == direction).mapToLong(p -> p.amount().minorUnits()).sum();
    }

    /** DEBIT positive, CREDIT negative, for one account. */
    private static long net(List<Posting> postings, UUID account) {
        return postings.stream().filter(p -> p.accountId().equals(account))
                .mapToLong(p -> p.direction() == EntryDirection.DEBIT ? p.amount().minorUnits() : -p.amount().minorUnits())
                .sum();
    }
}
