package com.junhyeok.wonjang.transfer.domain;

import com.junhyeok.wonjang.common.exception.ErrorCode;

public enum TransferErrorCode implements ErrorCode {
    INVALID_TRANSFER_ACCOUNT    // 출금·입금 계좌가 같거나 자산(ASSET) 계정이 아님
    ;
    @Override public String code() { return name(); }
}
