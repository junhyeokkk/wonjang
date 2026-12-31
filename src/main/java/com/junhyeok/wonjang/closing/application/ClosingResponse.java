package com.junhyeok.wonjang.closing.application;

import java.time.LocalDate;

// accountCount: 스냅샷을 저장한 계정 수
public record ClosingResponse(LocalDate closedThrough, int accountCount) {}
