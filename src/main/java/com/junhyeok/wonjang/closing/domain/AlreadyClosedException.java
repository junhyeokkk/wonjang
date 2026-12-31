package com.junhyeok.wonjang.closing.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.Map;

// 이미 마감된 날짜(이하)로 마감을 요청함. 응답: 409 ALREADY_CLOSED
public class AlreadyClosedException extends DomainException {
    public AlreadyClosedException(LocalDate closingDate, LocalDate closedThrough) {
        super(
                ClosingErrorCode.ALREADY_CLOSED,
                "이미 " + closedThrough + "까지 마감되었습니다",
                HttpStatus.CONFLICT,
                Map.of("closingDate", closingDate, "closedThrough", closedThrough)
        );
    }
}
