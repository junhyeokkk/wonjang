package com.junhyeok.wonjang.voucher.presentation;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import com.junhyeok.wonjang.voucher.application.*;

@RestController
@RequestMapping("/api/vouchers")
public class VoucherController {

    private final VoucherService voucherService;

    public VoucherController(VoucherService voucherService){
        this.voucherService = voucherService;
    }

    // F7: Idempotency-Key 는 선택. 재전송도 첫 응답과 똑같이 201 로 답한다.
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public VoucherResponse create(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody @Valid CreateVoucherRequest request) {
        return voucherService.create(request, userId, idempotencyKey);
    }

    // F2 전표 조회 (분개 포함). 없으면 404 VOUCHER_NOT_FOUND.
    @GetMapping("/{id}")
    public VoucherDetailResponse getVoucher(@PathVariable Long id) {
        return voucherService.getVoucher(id);
    }

    // F4 역분개. body 는 선택 — 둘 다 null 가능 (reverseDate=오늘, description 자동).
    @PostMapping("/{id}/reverse")
    @ResponseStatus(HttpStatus.CREATED)
    public VoucherResponse reverse(
            @PathVariable Long id,
            @RequestHeader("X-User-Id") String userId,
            @RequestBody(required = false) @Valid ReverseVoucherRequest request) {
        ReverseVoucherRequest safe = request != null ? request : new ReverseVoucherRequest(null, null);
        return voucherService.reverse(id, safe, userId);
    }
}

