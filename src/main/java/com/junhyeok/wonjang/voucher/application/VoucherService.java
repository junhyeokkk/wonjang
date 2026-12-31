package com.junhyeok.wonjang.voucher.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountNotFoundException;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.closing.domain.ClosingJdbcRepository;
import com.junhyeok.wonjang.closing.domain.PeriodClosedException;
import com.junhyeok.wonjang.voucher.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Service
public class VoucherService {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;   // vouchers.idempotency_key VARCHAR(64)

    private final VoucherRepository voucherRepo;
    private final EntryJdbcRepository entryRepo;
    private final AccountRepository accountRepo;
    private final VoucherJdbcRepository voucherJdbc;
    private final ObjectMapper objectMapper;
    private final WithdrawalGuard withdrawalGuard;
    private final ClosingJdbcRepository closingRepo;

    public VoucherService(VoucherRepository voucherRepo,
                          EntryJdbcRepository entryRepo,
                          AccountRepository accountRepo,
                          VoucherJdbcRepository voucherJdbc,
                          ObjectMapper objectMapper,
                          WithdrawalGuard withdrawalGuard,
                          ClosingJdbcRepository closingRepo
                          ){
        this.voucherRepo = voucherRepo;
        this.entryRepo = entryRepo;
        this.accountRepo = accountRepo;
        this.voucherJdbc = voucherJdbc;
        this.objectMapper = objectMapper;
        this.withdrawalGuard = withdrawalGuard;
        this.closingRepo = closingRepo;
    }

    // F7 멱등성: 같은 키·같은 본문이면 첫 응답 재반환 (AC-22), 다른 본문이면 422 (AC-23).
    // 실패한 요청은 롤백돼 키가 남지 않으므로 같은 키로 다시 시도할 수 있다.
    @Transactional
    public VoucherResponse create(CreateVoucherRequest req, String userId, String idempotencyKey) {
        // 0. 이미 처리한 키면 검증 없이 첫 응답 반환 — 그 사이 계정이 비활성화돼도 결과가 같아야 한다
        Optional<VoucherResponse> first = findFirstResponse(req, idempotencyKey);
        if (first.isPresent()) {
            return first.get();
        }
        String requestHash = idempotencyKey != null ? hash(req) : null;

        // 1. 균형 사전 검증
        long debit = sumBySide(req.entries(), EntrySide.DEBIT);
        long credit = sumBySide(req.entries(), EntrySide.CREDIT);
        if(debit != credit) {
            throw new UnbalancedVoucherException(debit, credit);
        }

        // 2. accountCode -> Account (NotFound,Inactive 던짐)
        List<EntryJdbcRepository.NewEntry> rows = buildEntryRows(req.entries());

        // 3. 마감된 날짜면 거절 (AC-21). 0번 조회 뒤에 같은 키가 커밋되고 곧바로 마감됐으면 첫 응답을 반환한다.
        LocalDate closedThrough = closingRepo.lockForPosting();
        if (isClosed(req.voucherDate(), closedThrough)) {
            return findFirstResponse(req, idempotencyKey)
                    .orElseThrow(() -> new PeriodClosedException(req.voucherDate(), closedThrough));
        }

        // 4. 잔액이 줄어드는 자산 계정을 잠그고 잔액 검사.
        //    락을 기다리는 사이 같은 키가 먼저 처리됐으면, 줄어든 잔액으로 거절하지 않고 첫 응답을 반환한다.
        List<WithdrawalGuard.Withdrawal> withdrawals = withdrawalGuard.lock(rows);
        if (!withdrawals.isEmpty()) {
            first = findFirstResponse(req, idempotencyKey);
            if (first.isPresent()) {
                return first.get();
            }
            withdrawalGuard.requireBalance(withdrawals, req.voucherDate());
        }

        // 5. voucher INSERT. 위 조회 뒤에 같은 키가 먼저 커밋됐으면 empty → 그 전표를 반환
        String placeholder = "TMP-" +java.util.UUID.randomUUID().toString().substring(0, 8);
        Optional<Long> inserted = voucherJdbc.insertUnlessKeyExists(new VoucherJdbcRepository.NewVoucher(
                placeholder, req.voucherDate(), req.description(), idempotencyKey, requestHash, userId));
        if (inserted.isEmpty()) {
            return replay(idempotencyKey, requestHash).orElseThrow();
        }
        long voucherId = inserted.get();

        // 6. voucher_no 조립 + UPDATE
        String voucherNo = "V-" + req.voucherDate().format(YMD) + "-" + String.format("%06d", voucherId);
        voucherJdbc.updateVoucherNo(voucherId, voucherNo);

        // 7. entries batch INSERT
        entryRepo.insertAll(voucherId, rows);

        return new VoucherResponse(voucherId, voucherNo, req.voucherDate(), debit, credit);
    }

    @Transactional(readOnly = true)
    public VoucherDetailResponse getVoucher(long id) {
        Voucher voucher = voucherRepo.findById(id).orElseThrow(() -> new VoucherNotFoundException(id));
        return VoucherDetailResponse.from(voucher, entryRepo.findDetailsByVoucherId(id));
    }

    // 이 키로 이미 만든 전표의 응답. 키가 없거나 처음 보는 키면 empty, 다른 본문에 쓴 키면 422.
    private Optional<VoucherResponse> findFirstResponse(CreateVoucherRequest req, String idempotencyKey) {
        if (idempotencyKey == null) {
            return Optional.empty();
        }
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new InvalidIdempotencyKeyException(MAX_IDEMPOTENCY_KEY_LENGTH);
        }
        return replay(idempotencyKey, hash(req));
    }

    // F4 역분개:
    //   1) 원본 조회 — 없으면 404 (VoucherNotFoundException)
    //   2) 원본이 역분개 전표면 422 (CannotReverseReversalException)   AC-27
    //   3) 이미 역분개됐으면 409 (AlreadyReversedException)              AC-15
    //   4) 원본 entries 를 side 반전해서 새 전표에 복사                   AC-13
    //   5) 새 전표의 reverses_voucher_id 로 원본 id 세팅                   AC-14
    //   6) voucher_no 는 생성과 동일 패턴 "V-yyyyMMdd-NNNNNN"
    //   7) 역분개 일자가 마감일 이하면 422 (PeriodClosedException). 원본 일자는 마감됐어도 된다   AC-28
    //   8) 역분개로 자산 계정 잔액이 음수가 되면 422 (InsufficientBalanceException) — 이미 쓴 입금은 못 되돌린다
    @Transactional
    public VoucherResponse reverse(long originalId, ReverseVoucherRequest req, String userId) {
        Voucher original = voucherRepo.findById(originalId)
                .orElseThrow(() -> new VoucherNotFoundException(originalId));

        if (original.getReversesVoucherId() != null) {
            throw new CannotReverseReversalException(originalId, original.getReversesVoucherId());
        }

        // 원본 entries 를 side 반전. 락은 "이미 역분개됐나" 확인보다 먼저 —
        // 동시 역분개 두 건 중 늦은 쪽이 잔액 부족이 아니라 ALREADY_REVERSED 를 받는다.
        List<EntryJdbcRepository.NewEntry> originals = entryRepo.findByVoucherId(originalId);
        List<EntryJdbcRepository.NewEntry> reversed = new ArrayList<>(originals.size());
        long debit = 0, credit = 0;
        for (EntryJdbcRepository.NewEntry e : originals) {
            EntrySide flipped = e.side() == EntrySide.DEBIT ? EntrySide.CREDIT : EntrySide.DEBIT;
            reversed.add(new EntryJdbcRepository.NewEntry(e.accountId(), flipped, e.amount(), e.lineNo()));
            if (flipped == EntrySide.DEBIT) debit += e.amount(); else credit += e.amount();
        }
        LocalDate closedThrough = closingRepo.lockForPosting();
        List<WithdrawalGuard.Withdrawal> withdrawals = withdrawalGuard.lock(reversed);

        voucherRepo.findByReversesVoucherId(originalId).ifPresent(existing -> {
            throw new AlreadyReversedException(originalId, existing.getId());
        });

        LocalDate reverseDate = req.reverseDate() != null ? req.reverseDate() : LocalDate.now();
        if (isClosed(reverseDate, closedThrough)) {
            throw new PeriodClosedException(reverseDate, closedThrough);
        }
        withdrawalGuard.requireBalance(withdrawals, reverseDate);

        String description = req.description() != null
                ? req.description()
                : "Reversal of " + original.getVoucherNo();

        // 1) voucher INSERT (reversesVoucherId 세팅, voucher_no 는 placeholder 뒤에 UPDATE)
        String placeholder = "TMP-" + java.util.UUID.randomUUID().toString().substring(0, 8);
        Voucher reversal = Voucher.reversal(placeholder, reverseDate, description, originalId, userId);
        Voucher saved = voucherRepo.save(reversal);
        voucherRepo.flush();

        String voucherNo = "V-" + reverseDate.format(YMD) + "-" + String.format("%06d", saved.getId());
        voucherJdbc.updateVoucherNo(saved.getId(), voucherNo);

        // 2) 반전한 entries 를 새 전표에 batch INSERT
        entryRepo.insertAll(saved.getId(), reversed);

        return VoucherResponse.from(saved, voucherNo, debit, credit);
    }

    private static boolean isClosed(LocalDate date, LocalDate closedThrough) {
        return closedThrough != null && !date.isAfter(closedThrough);
    }

    private Optional<VoucherResponse> replay(String idempotencyKey, String requestHash) {
        return voucherJdbc.findByIdempotencyKey(idempotencyKey).map(v -> {
            if (!requestHash.equals(v.requestHash())) {
                throw new IdempotencyConflictException(idempotencyKey);
            }
            return new VoucherResponse(v.id(), v.voucherNo(), v.voucherDate(), v.debitTotal(), v.creditTotal());
        });
    }

    // 파싱된 요청을 해시한다. 공백·필드 순서만 다른 본문은 같은 요청으로 본다.
    private String hash(CreateVoucherRequest req) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(objectMapper.writeValueAsBytes(req));
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private long sumBySide(List<EntryLine> entries, EntrySide side) {
        return entries.stream()
                .filter(e -> e.side() == side)
                .mapToLong(EntryLine::amount)
                .sum();
    }

    private List<EntryJdbcRepository.NewEntry> buildEntryRows(List<EntryLine> entries){
        List<EntryJdbcRepository.NewEntry> rows = new ArrayList<>(entries.size());
        short lineNo = 1;
        for(EntryLine entry : entries){
            Account acc = accountRepo.findByCode(entry.accountCode())
                    .orElseThrow(() -> new AccountNotFoundException(entry.accountCode()));
            if(!acc.isActive()) {
                throw new AccountInactiveException(entry.accountCode());
            }
            rows.add(new EntryJdbcRepository.NewEntry(acc.getId(), entry.side(), entry.amount(), lineNo++));
        }
        return rows;
    }
}

