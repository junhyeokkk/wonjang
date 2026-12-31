package com.junhyeok.wonjang.closing.application;

import com.junhyeok.wonjang.closing.domain.AlreadyClosedException;
import com.junhyeok.wonjang.closing.domain.ClosingJdbcRepository;
import com.junhyeok.wonjang.closing.domain.InvalidClosingDateException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Service
public class ClosingService {

    private final ClosingJdbcRepository closingRepo;

    public ClosingService(ClosingJdbcRepository closingRepo) {
        this.closingRepo = closingRepo;
    }

    // F6 일마감: 계정별 누적 합계를 스냅샷으로 저장하고 (AC-19), 그 날짜까지 입력을 잠근다 (AC-21).
    // 며칠을 건너뛰고 마감해도 된다. 그 사이 날짜도 함께 잠긴다.
    @Transactional
    public ClosingResponse close(CreateClosingRequest req, String userId) {
        LocalDate closingDate = req.closingDate();
        LocalDate today = LocalDate.now();
        if (closingDate.isAfter(today)) {
            throw new InvalidClosingDateException(closingDate, today);
        }

        // 락이 스냅샷 계산보다 먼저. 순서가 바뀌면 계산 뒤에 커밋된 전표가 스냅샷에서 빠진다.
        LocalDate closedThrough = closingRepo.lockForClosing();
        if (closedThrough != null && !closingDate.isAfter(closedThrough)) {
            throw new AlreadyClosedException(closingDate, closedThrough);
        }

        int accountCount = closingRepo.createSnapshots(closingDate);
        closingRepo.closeThrough(closingDate, userId);
        return new ClosingResponse(closingDate, accountCount);
    }
}
