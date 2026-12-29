package com.junhyeok.wonjang.transfer.application;

import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountNotFoundException;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.ledger.domain.LedgerJdbcRepository;
import com.junhyeok.wonjang.transfer.domain.AccountLockRepository;
import com.junhyeok.wonjang.transfer.domain.InsufficientBalanceException;
import com.junhyeok.wonjang.transfer.domain.InvalidTransferAccountException;
import com.junhyeok.wonjang.voucher.application.CreateVoucherRequest;
import com.junhyeok.wonjang.voucher.application.EntryLine;
import com.junhyeok.wonjang.voucher.application.VoucherResponse;
import com.junhyeok.wonjang.voucher.application.VoucherService;
import com.junhyeok.wonjang.voucher.domain.EntrySide;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
public class TransferService {

    private final AccountRepository accountRepo;
    private final AccountLockRepository accountLock;
    private final LedgerJdbcRepository ledgerRepo;
    private final VoucherService voucherService;

    public TransferService(AccountRepository accountRepo,
                           AccountLockRepository accountLock,
                           LedgerJdbcRepository ledgerRepo,
                           VoucherService voucherService) {
        this.accountRepo = accountRepo;
        this.accountLock = accountLock;
        this.ledgerRepo = ledgerRepo;
        this.voucherService = voucherService;
    }

    // F8 내부 이체 = 전표 1건 (입금 계좌 DEBIT + 출금 계좌 CREDIT). 균형·비활성·멱등성은 전표 입력이 처리한다.
    // 같은 계좌에서 나가는 이체는 출금 계정 행 락으로 한 줄로 세운다. 잠그지 않으면 동시 이체 두 건이
    // 같은 잔액을 보고 둘 다 통과한다 (ADR-003).
    @Transactional
    public VoucherResponse transferInternal(InternalTransferRequest req, String userId, String idempotencyKey) {
        if (req.fromAccountCode().equals(req.toAccountCode())) {
            throw InvalidTransferAccountException.sameAccount(req.fromAccountCode());
        }
        long fromAccountId = accountLock.lockForWithdrawal(req.fromAccountCode())
                .orElseThrow(() -> new AccountNotFoundException(req.fromAccountCode()));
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

        // 재전송 확인은 락 뒤, 잔액 검사 앞. 첫 이체로 잔액이 줄었어도 재전송은 첫 응답을 받아야 한다.
        Optional<VoucherResponse> first = voucherService.findFirstResponse(voucher, idempotencyKey);
        if (first.isPresent()) {
            return first.get();
        }

        long available = ledgerRepo.minDebitMinusCreditFrom(fromAccountId, req.transferDate());
        if (available < req.amount()) {
            throw new InsufficientBalanceException(req.fromAccountCode(), available, req.amount());
        }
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
