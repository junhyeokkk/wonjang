package com.junhyeok.wonjang.transfer.application;

import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountNotFoundException;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.transfer.domain.InvalidTransferAccountException;
import com.junhyeok.wonjang.voucher.application.CreateVoucherRequest;
import com.junhyeok.wonjang.voucher.application.EntryLine;
import com.junhyeok.wonjang.voucher.application.VoucherResponse;
import com.junhyeok.wonjang.voucher.application.VoucherService;
import com.junhyeok.wonjang.voucher.domain.EntrySide;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class TransferService {

    private final AccountRepository accountRepo;
    private final VoucherService voucherService;

    public TransferService(AccountRepository accountRepo, VoucherService voucherService) {
        this.accountRepo = accountRepo;
        this.voucherService = voucherService;
    }

    // F8 내부 이체 = 전표 1건 (입금 계좌 DEBIT + 출금 계좌 CREDIT). 균형·비활성·멱등성은 전표 입력이 처리한다.
    // 계정 행을 잠그지 않는다 — 갱신할 잔액 컬럼이 없어 이체끼리 경합하지 않는다 (ADR-003).
    // 그래서 출금 계좌의 잔액 부족도 검사하지 않는다. 검사하려면 출금 계정 행 락이 필요하다.
    @Transactional
    public VoucherResponse transferInternal(InternalTransferRequest req, String userId, String idempotencyKey) {
        if (req.fromAccountCode().equals(req.toAccountCode())) {
            throw InvalidTransferAccountException.sameAccount(req.fromAccountCode());
        }
        requireAsset(req.fromAccountCode());
        requireAsset(req.toAccountCode());

        CreateVoucherRequest voucher = new CreateVoucherRequest(
                req.transferDate(),
                req.description(),
                List.of(
                        new EntryLine(req.toAccountCode(), EntrySide.DEBIT, req.amount()),
                        new EntryLine(req.fromAccountCode(), EntrySide.CREDIT, req.amount())
                )
        );
        return voucherService.create(voucher, userId, idempotencyKey);
    }

    // 계좌는 자산 계정이다. 부채·수익 등은 CREDIT 이 증가라 "출금"의 뜻이 뒤집힌다.
    private void requireAsset(String code) {
        Account account = accountRepo.findByCode(code)
                .orElseThrow(() -> new AccountNotFoundException(code));
        if (account.getType() != AccountType.ASSET) {
            throw InvalidTransferAccountException.notAsset(code, account.getType());
        }
    }
}
