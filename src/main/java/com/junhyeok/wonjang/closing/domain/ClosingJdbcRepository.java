package com.junhyeok.wonjang.closing.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;

@Repository
public class ClosingJdbcRepository {

    private final JdbcTemplate jdbc;

    public ClosingJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 전표 입력용. 마감일을 읽고, 이 트랜잭션이 끝날 때까지 마감이 시작되지 못하게 한다.
    // FOR SHARE 끼리는 막지 않으므로 전표 입력끼리는 기다리지 않는다. 마감 전이면 null.
    public LocalDate lockForPosting() {
        return jdbc.queryForObject("SELECT closed_through FROM ledger_state WHERE id = 1 FOR SHARE", LocalDate.class);
    }

    // 마감용. 진행 중인 전표 입력이 모두 끝나길 기다리고, 마감이 끝날 때까지 새 입력을 세운다.
    public LocalDate lockForClosing() {
        return jdbc.queryForObject("SELECT closed_through FROM ledger_state WHERE id = 1 FOR UPDATE", LocalDate.class);
    }

    // 전 계정의 closingDate 까지 누적 차변·대변을 저장하고 계정 수를 반환한다. 분개 없는 계정은 (0, 0).
    // 직전 스냅샷에 더하지 않고 entries 에서 새로 계산한다 — 앞 스냅샷이 틀려도 번지지 않는다.
    public int createSnapshots(LocalDate closingDate) {
        String sql = """
                INSERT INTO balance_snapshots (account_id, as_of_date, debit_total, credit_total)
                SELECT a.id, CAST(? AS DATE),
                       COALESCE(SUM(p.amount) FILTER (WHERE p.side = 'DEBIT'),  0),
                       COALESCE(SUM(p.amount) FILTER (WHERE p.side = 'CREDIT'), 0)
                FROM accounts a
                LEFT JOIN (
                    SELECT e.account_id, e.side, e.amount
                    FROM entries e JOIN vouchers v ON v.id = e.voucher_id
                    WHERE v.voucher_date <= ?
                ) p ON p.account_id = a.id
                GROUP BY a.id
                """;
        return jdbc.update(sql, closingDate, closingDate);
    }

    public void closeThrough(LocalDate closingDate, String userId) {
        jdbc.update("UPDATE ledger_state SET closed_through = ? WHERE id = 1", closingDate);
        jdbc.update("INSERT INTO closings (closed_through, created_by) VALUES (?, ?)", closingDate, userId);
    }
}
