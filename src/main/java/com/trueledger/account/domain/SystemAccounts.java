package com.trueledger.account.domain;

/** Account numbers of the system accounts seeded by Flyway migrations. */
public final class SystemAccounts {

    /** The bank's cash (ASSET). Counter-entry of every deposit and withdrawal. Seeded in V4. */
    public static final String CASH = "SYSTEM_CASH";

    private SystemAccounts() {
    }
}
