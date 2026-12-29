package com.junhyeok.wonjang.voucher.application;

import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.ledger.domain.LedgerJdbcRepository;
import com.junhyeok.wonjang.voucher.domain.AccountLockRepository;
import com.junhyeok.wonjang.voucher.domain.EntryJdbcRepository.NewEntry;
import com.junhyeok.wonjang.voucher.domain.EntrySide;
import com.junhyeok.wonjang.voucher.domain.InsufficientBalanceException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// 자산 계정 잔액이 음수가 되는 전표를 막는다 (ADR-003).
// 반드시 lock → requireBalance → entries INSERT 순서로 한 트랜잭션에서 쓴다.
@Component
class WithdrawalGuard {

    private final AccountRepository accountRepo;
    private final AccountLockRepository accountLock;
    private final LedgerJdbcRepository ledgerRepo;

    WithdrawalGuard(AccountRepository accountRepo, AccountLockRepository accountLock,
                    LedgerJdbcRepository ledgerRepo) {
        this.accountRepo = accountRepo;
        this.accountLock = accountLock;
        this.ledgerRepo = ledgerRepo;
    }

    record Withdrawal(Account account, long amount) {}

    // 이 분개들로 잔액이 줄어드는 자산 계정을 모두 잠근다. 줄어드는 자산 계정이 없으면 락도 없다.
    // 한 전표가 여러 계정을 줄일 수 있으므로 항상 id 순으로 잠근다 — 순서가 엇갈리면 교착이 난다.
    List<Withdrawal> lock(List<NewEntry> rows) {
        Map<Long, Long> decrease = new HashMap<>();     // 계정별 대변 합 - 차변 합
        for (NewEntry row : rows) {
            long signed = row.side() == EntrySide.CREDIT ? row.amount() : -row.amount();
            decrease.merge(row.accountId(), signed, Math::addExact);
        }
        decrease.values().removeIf(amount -> amount <= 0);

        List<Withdrawal> withdrawals = accountRepo.findAllById(decrease.keySet()).stream()
                .filter(account -> account.getType() == AccountType.ASSET)
                .sorted(Comparator.comparing(Account::getId))
                .map(account -> new Withdrawal(account, decrease.get(account.getId())))
                .toList();
        withdrawals.forEach(w -> accountLock.lockForWithdrawal(w.account().getId()));
        return withdrawals;
    }

    void requireBalance(List<Withdrawal> withdrawals, LocalDate voucherDate) {
        for (Withdrawal w : withdrawals) {
            long available = ledgerRepo.minDebitMinusCreditFrom(w.account().getId(), voucherDate);
            if (available < w.amount()) {
                throw new InsufficientBalanceException(w.account().getCode(), available, w.amount());
            }
        }
    }
}
