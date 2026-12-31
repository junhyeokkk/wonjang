package com.junhyeok.wonjang.closing.domain;

import com.junhyeok.wonjang.common.exception.DomainException;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.Map;

// 마감된 날짜로 전표를 넣으려 함. 응답: 422 PERIOD_CLOSED
public class PeriodClosedException extends DomainException {
    public PeriodClosedException(LocalDate voucherDate, LocalDate closedThrough) {
        super(
                ClosingErrorCode.PERIOD_CLOSED,
                closedThrough + "까지 마감되어 " + voucherDate + " 전표를 넣을 수 없습니다",
                HttpStatus.UNPROCESSABLE_ENTITY,
                Map.of("voucherDate", voucherDate, "closedThrough", closedThrough)
        );
    }
}
