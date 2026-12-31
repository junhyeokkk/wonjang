package com.junhyeok.wonjang.closing.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.Map;

// 미래 날짜로 마감을 요청함. 마감은 되돌릴 수 없어서, 받아 주면 그날까지 전표를 못 넣는다.
// 응답: 422 INVALID_CLOSING_DATE
public class InvalidClosingDateException extends DomainException {
    public InvalidClosingDateException(LocalDate closingDate, LocalDate today) {
        super(
                ClosingErrorCode.INVALID_CLOSING_DATE,
                "아직 오지 않은 날짜는 마감할 수 없습니다: " + closingDate,
                HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("closingDate", closingDate, "today", today)
        );
    }
}
