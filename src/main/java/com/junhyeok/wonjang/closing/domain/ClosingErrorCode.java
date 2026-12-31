package com.junhyeok.wonjang.closing.domain;

import com.junhyeok.wonjang.common.exception.ErrorCode;

public enum ClosingErrorCode implements ErrorCode {
    PERIOD_CLOSED,          // 마감일 이하 날짜로 전표 입력·역분개·이체 (AC-21, AC-28)
    ALREADY_CLOSED,         // 이미 마감된 날짜(이하)로 마감 요청
    INVALID_CLOSING_DATE    // 아직 오지 않은 날짜로 마감 요청
    ;
    @Override public String code() { return name(); }
}
