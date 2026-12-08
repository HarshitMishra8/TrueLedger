package com.trueledger.support;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.test.util.ReflectionTestUtils;

import com.trueledger.account.domain.Account;
import com.trueledger.account.domain.AccountNumber;
import com.trueledger.account.domain.AccountType;

/**
 * In-memory accounts for unit tests (no database).
 *
 * <p>Production code can only open customer LIABILITY accounts; system accounts come from
 * migrations. Tests need other shapes (an ASSET like SYSTEM_CASH, an overdraft account,
 * a preset balance), so this fixture adjusts fields by reflection. Test-only on purpose:
 * we do not add production methods that the application itself would never call.
 */
public final class TestAccounts {

    public static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
    private static final AtomicLong SEQUENCE = new AtomicLong(1);

    private TestAccounts() {
    }

    /** A customer LIABILITY account (credit-normal, no overdraft) with the given balance in paise. */
    public static Account customer(long balancePaise) {
        Account account = Account.openCustomerAccount(UUID.randomUUID(), AccountNumber.fromSequence(SEQUENCE.getAndIncrement()), "INR", NOW);
        ReflectionTestUtils.setField(account, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(account, "balance", balancePaise);
        return account;
    }

    /** Like SYSTEM_CASH: an ASSET (debit-normal), no overdraft. */
    public static Account systemCash(long balancePaise) {
        Account account = customer(balancePaise);
        ReflectionTestUtils.setField(account, "type", AccountType.ASSET);
        ReflectionTestUtils.setField(account, "accountNumber", "SYSTEM_CASH");
        return account;
    }

    /** A customer account that may go negative. */
    public static Account withOverdraft(long balancePaise) {
        Account account = customer(balancePaise);
        ReflectionTestUtils.setField(account, "overdraftAllowed", true);
        return account;
    }
}
