package com.junhyeok.wonjang.common.exception;

import org.springframework.http.HttpStatus;

// X-User-Id 가 비었거나 created_by 컬럼 길이(50자)를 넘음. 응답: 400 INVALID_PARAMETER
public class InvalidUserIdException extends DomainException {
    public InvalidUserIdException(int maxLength) {
        super(
                () -> "INVALID_PARAMETER",
                "X-User-Id must be 1 to " + maxLength + " characters",
                HttpStatus.BAD_REQUEST,
                "X-User-Id"
        );
    }
}
