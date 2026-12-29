package com.junhyeok.wonjang.transfer.domain;

import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.util.Map;

// 이체할 수 없는 계좌 조합. 응답: 422 INVALID_TRANSFER_ACCOUNT
public class InvalidTransferAccountException extends DomainException {

    private InvalidTransferAccountException(String message, Object detail) {
        super(TransferErrorCode.INVALID_TRANSFER_ACCOUNT, message, HttpStatus.UNPROCESSABLE_ENTITY, detail);
    }

    public static InvalidTransferAccountException sameAccount(String code) {
        return new InvalidTransferAccountException(
                "출금 계좌와 입금 계좌가 같습니다: " + code, Map.of("accountCode", code));
    }

    public static InvalidTransferAccountException notAsset(String code, AccountType type) {
        return new InvalidTransferAccountException(
                "자산 계정끼리만 이체할 수 있습니다: " + code,
                Map.of("accountCode", code, "accountType", type.name()));
    }
}
