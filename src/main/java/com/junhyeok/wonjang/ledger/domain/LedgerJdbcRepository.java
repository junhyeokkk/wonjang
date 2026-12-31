package com.junhyeok.wonjang.ledger.domain;

import com.junhyeok.wonjang.ledger.application.LedgerLine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

// 조회 전용 Repository
// 왜 JdbcTemplate? ADR / F2 교훈:
//   - 쓰기(entries INSERT)는 trigger 타이밍 때문에 JdbcTemplate 강제였고,
//   - 조회는 JPA OK 지만 "SUM() OVER (ORDER BY ...)" 윈도우 함수 + 결과 매핑은
//     raw SQL + RowMapper 가 훨씬 간결.
@Repository
public class LedgerJdbcRepository {

    private final JdbcTemplate jdbc;

    public LedgerJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // from 직전까지 쌓인 (차변 합 - 대변 합) 부호 보정은 서비스에서
    // from == null 이면 기초 잔액 개념 없음 → 0
    public long sumDebitMinusCreditBefore(long accountId, LocalDate from) {
        return from == null ? 0L : sumDebitMinusCreditAsOf(accountId, from.minusDays(1));
    }

    // 기간 내 원장 줄 목록 (전표일↑, 같은 날이면 entry.id↑)
    // 각 줄 balance = opening + sign * (그 줄까지의 차변-대변 누적)
    // from, to 는 선택 (null 이면 해당 방향 제한 없음)
    public List<LedgerLine> findLines(long accountId, LocalDate from, LocalDate to,
                                      long openingBalance, int signMultiplier) {

        String sql = """
           SELECT
             v.voucher_date,
             v.voucher_no,
             v.description,
             CASE WHEN e.side='DEBIT'  THEN e.amount ELSE 0 END AS debit,
             CASE WHEN e.side='CREDIT' THEN e.amount ELSE 0 END AS credit,
             SUM(CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END)
               OVER (ORDER BY v.voucher_date, e.id
                     ROWS BETWEEN UNBOUNDED PRECEDING AND CURRENT ROW) AS running_raw
           FROM entries e
           JOIN vouchers v ON v.id = e.voucher_id
           WHERE e.account_id = ?
             AND (CAST(? AS DATE) IS NULL OR v.voucher_date >= ?)
             AND (CAST(? AS DATE) IS NULL OR v.voucher_date <= ?)
           ORDER BY v.voucher_date, e.id
           """;

        return jdbc.query(
                sql,
                (rs, rowNum) -> {
                    LocalDate voucherDate = rs.getObject("voucher_date", LocalDate.class);
                    String voucherNo      = rs.getString("voucher_no");
                    String description    = rs.getString("description");
                    long debit            = rs.getLong("debit");
                    long credit           = rs.getLong("credit");
                    long runningRaw       = rs.getLong("running_raw");

                    long balance = openingBalance + signMultiplier * runningRaw;

                    return new LedgerLine(voucherDate, voucherNo, description, debit, credit, balance);
                },
                accountId, from, from, to, to
        );
    }

    // from 부터 그 뒤 모든 날짜의 일말 (차변 합 - 대변 합) 중 최솟값.
    // from 날짜로 이만큼까지 빼도 이후 어느 날의 잔액도 음수가 되지 않는다.
    public long minDebitMinusCreditFrom(long accountId, LocalDate from) {
        Snapshot base = latestSnapshot(accountId, from);
        String sql = """
           SELECT MIN(running) FROM (
             SELECT SUM(delta) OVER (ORDER BY day) AS running
             FROM (
               SELECT CAST(? AS DATE) AS day, CAST(? AS BIGINT) AS delta
               UNION ALL
               SELECT GREATEST(v.voucher_date, CAST(? AS DATE)),
                      CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END
               FROM entries e JOIN vouchers v ON v.id = e.voucher_id
               WHERE e.account_id = ? AND v.voucher_date > ?
             ) deltas
           ) balances
           """;
        return jdbc.queryForObject(sql, Long.class,
                from, base.debitMinusCredit(), from, accountId, base.asOfDate());
    }

    // asOf 까지 쌓인 (차변 합 - 대변 합) 부호 보정은 서비스에서
    // asOf == null 이면 전 기간 합산
    // 가장 가까운 마감 스냅샷에 그 뒤 분개만 더한다 (AC-20, ADR-004)
    public long sumDebitMinusCreditAsOf(long accountId, LocalDate asOf) {
        Snapshot base = latestSnapshot(accountId, asOf);
        String sql = """
           SELECT COALESCE(SUM(CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END), 0)
           FROM entries e JOIN vouchers v ON v.id = e.voucher_id
           WHERE e.account_id = ?
           AND v.voucher_date > ?
           AND (CAST(? AS DATE) IS NULL OR v.voucher_date <= ?)
           """;
        long after = jdbc.queryForObject(sql, Long.class, accountId, base.asOfDate(), asOf, asOf);
        return base.debitMinusCredit() + after;
    }

    // asOf 이하의 가장 최근 스냅샷. asOf == null 이면 전체에서 가장 최근.
    // 마감된 날짜에는 분개가 더 들어오지 않으므로, 이 조회와 이후 분개 합산 사이에 새 마감이 끝나도 결과는 같다.
    private Snapshot latestSnapshot(long accountId, LocalDate asOf) {
        String sql = """
           SELECT as_of_date, debit_total - credit_total AS debit_minus_credit
           FROM balance_snapshots
           WHERE account_id = ? AND (CAST(? AS DATE) IS NULL OR as_of_date <= ?)
           ORDER BY as_of_date DESC
           LIMIT 1
           """;
        return jdbc.query(sql, (rs, i) -> new Snapshot(
                rs.getObject("as_of_date", LocalDate.class), rs.getLong("debit_minus_credit")
        ), accountId, asOf, asOf).stream().findFirst().orElse(Snapshot.NONE);
    }

    private record Snapshot(LocalDate asOfDate, long debitMinusCredit) {
        // 마감 전이거나 마감 뒤에 만든 계정: 0원에서 시작해 모든 분개를 더한다. LocalDate.MIN 은 JDBC 드라이버가 -infinity 로 보낸다.
        static final Snapshot NONE = new Snapshot(LocalDate.MIN, 0L);
    }
}
