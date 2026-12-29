package com.junhyeok.wonjang.voucher.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.util.Map;

// 전표를 넣으면 자산 계정 잔액이 음수가 됨. 응답: 422 INSUFFICIENT_BALANCE
public class InsufficientBalanceException extends DomainException {
    public InsufficientBalanceException(String accountCode, long availableBalance, long amount) {
        super(
                VoucherErrorCode.INSUFFICIENT_BALANCE,
                "계좌 잔액이 부족합니다: " + accountCode,
                HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("accountCode", accountCode, "availableBalance", availableBalance, "amount", amount)
        );
    }
}
