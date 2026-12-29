package com.junhyeok.wonjang.transfer.application;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

// POST /api/transfers/internal 바디
public record InternalTransferRequest(
        @NotNull LocalDate transferDate,
        @NotBlank String fromAccountCode,   // 출금 계좌
        @NotBlank String toAccountCode,     // 입금 계좌
        @Positive long amount,
        @Size(max = 200) String description
) {}
