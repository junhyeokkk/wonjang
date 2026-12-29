package com.junhyeok.wonjang.voucher.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.util.Map;

// 같은 Idempotency-Key 로 다른 본문을 보냄 (AC-23). 응답: 422 UNPROCESSABLE_ENTITY
public class IdempotencyConflictException extends DomainException {
    public IdempotencyConflictException(String idempotencyKey) {
        super(
                VoucherErrorCode.IDEMPOTENCY_CONFLICT,
                "Idempotency-Key already used with a different request body: " + idempotencyKey,
                HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("idempotencyKey", idempotencyKey)
        );
    }
}
