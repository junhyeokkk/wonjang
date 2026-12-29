package com.junhyeok.wonjang.voucher.application;

import com.junhyeok.wonjang.voucher.domain.EntryJdbcRepository.EntryDetail;
import com.junhyeok.wonjang.voucher.domain.EntrySide;
import com.junhyeok.wonjang.voucher.domain.Voucher;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

// 전표 단건 조회 응답. 전표 헤더 + 분개(line_no 순).
public record VoucherDetailResponse(
        Long id,
        String voucherNo,
        LocalDate voucherDate,
        String description,
        Long reversesVoucherId,     // 역분개 전표면 원본 id, 아니면 null
        String createdBy,
        OffsetDateTime createdAt,
        long debitTotal,
        long creditTotal,
        List<EntryDetail> entries
) {
    public static VoucherDetailResponse from(Voucher v, List<EntryDetail> entries) {
        return new VoucherDetailResponse(
                v.getId(),
                v.getVoucherNo(),
                v.getVoucherDate(),
                v.getDescription(),
                v.getReversesVoucherId(),
                v.getCreatedBy(),
                v.getCreatedAt(),
                sum(entries, EntrySide.DEBIT),
                sum(entries, EntrySide.CREDIT),
                entries
        );
    }

    private static long sum(List<EntryDetail> entries, EntrySide side) {
        return entries.stream().filter(e -> e.side() == side).mapToLong(EntryDetail::amount).sum();
    }
}
