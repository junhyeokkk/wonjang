package com.junhyeok.wonjang.transfer.presentation;

import com.junhyeok.wonjang.transfer.application.InternalTransferRequest;
import com.junhyeok.wonjang.transfer.application.TransferService;
import com.junhyeok.wonjang.voucher.application.VoucherResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferService transferService;

    public TransferController(TransferService transferService) {
        this.transferService = transferService;
    }

    // F8 내부 이체. 응답은 만들어진 전표. Idempotency-Key 는 POST /api/vouchers 와 같은 규칙(선택).
    @PostMapping("/internal")
    @ResponseStatus(HttpStatus.CREATED)
    public VoucherResponse transferInternal(
            @RequestHeader("X-User-Id") String userId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody @Valid InternalTransferRequest request) {
        return transferService.transferInternal(request, userId, idempotencyKey);
    }
}
