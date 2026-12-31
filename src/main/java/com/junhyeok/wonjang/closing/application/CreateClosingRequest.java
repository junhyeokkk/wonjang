package com.junhyeok.wonjang.closing.application;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

// POST /api/closings 바디. closingDate 당일까지 마감한다.
public record CreateClosingRequest(@NotNull LocalDate closingDate) {}
