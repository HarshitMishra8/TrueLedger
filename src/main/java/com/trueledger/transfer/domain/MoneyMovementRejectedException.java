package com.trueledger.transfer.domain;

import java.util.UUID;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;
import com.trueledger.common.money.Money;

/** A deposit, withdrawal or transfer that breaks a business rule. Always a 422. */
public class MoneyMovementRejectedException extends ApiException {

    private MoneyMovementRejectedException(ErrorCode code, String detail) {
        super(code, detail);
    }

    public static MoneyMovementRejectedException amountLimitExceeded(Money max) {
        return new MoneyMovementRejectedException(ErrorCode.AMOUNT_LIMIT_EXCEEDED,
                "Amount exceeds the per-transaction limit of " + max.toDecimalString());
    }

    public static MoneyMovementRejectedException accountNotActive(UUID accountId) {
        return new MoneyMovementRejectedException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                "Account " + accountId + " is not active");
    }

    public static MoneyMovementRejectedException accountNotEligible(UUID accountId) {
        return new MoneyMovementRejectedException(ErrorCode.ACCOUNT_NOT_ELIGIBLE,
                "Account " + accountId + " cannot be used for this operation");
    }

    public static MoneyMovementRejectedException sameAccount() {
        return new MoneyMovementRejectedException(ErrorCode.SAME_ACCOUNT_TRANSFER,
                "Source and destination accounts must be different");
    }
}
