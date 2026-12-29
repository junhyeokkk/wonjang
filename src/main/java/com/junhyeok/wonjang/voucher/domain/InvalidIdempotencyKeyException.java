package com.junhyeok.wonjang.voucher.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

// Idempotency-Key 가 비었거나 컬럼 길이(64자)를 넘음. 응답: 400 INVALID_PARAMETER
public class InvalidIdempotencyKeyException extends DomainException {
    public InvalidIdempotencyKeyException(int maxLength) {
        super(
                () -> "INVALID_PARAMETER",
                "Idempotency-Key must be 1 to " + maxLength + " characters",
                HttpStatus.BAD_REQUEST,
                "Idempotency-Key"
        );
    }
}
