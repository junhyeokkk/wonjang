package com.junhyeok.wonjang.transfer.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.util.Map;

// 출금 계좌 잔액이 이체 금액보다 적음. 응답: 422 INSUFFICIENT_BALANCE
public class InsufficientBalanceException extends DomainException {
    public InsufficientBalanceException(String accountCode, long availableBalance, long amount) {
        super(
                TransferErrorCode.INSUFFICIENT_BALANCE,
                "출금 계좌의 잔액이 부족합니다: " + accountCode,
                HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("accountCode", accountCode, "availableBalance", availableBalance, "amount", amount)
        );
    }
}
