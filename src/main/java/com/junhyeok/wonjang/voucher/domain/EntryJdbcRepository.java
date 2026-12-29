package com.junhyeok.wonjang.voucher.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class EntryJdbcRepository {

    private final JdbcTemplate jdbc;

    public EntryJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAll(long voucherId, List<NewEntry> lines){
        String sql =  """
                    INSERT INTO entries (voucher_id, account_id, side, amount, line_no)
                    VALUES (?, ?, ?, ?, ?)
                """;
        jdbc.batchUpdate(sql, lines, lines.size(), (ps, line) -> {
            ps.setLong(1, voucherId);
            ps.setLong(2, line.accountId());
            ps.setString(3, line.side().name());
            ps.setLong(4, line.amount());
            ps.setShort(5, line.lineNo());
        });
    }

    // 역분개용 원본 entries 조회. line_no 순.
    public List<NewEntry> findByVoucherId(long voucherId) {
        String sql = """
                    SELECT account_id, side, amount, line_no
                    FROM entries
                    WHERE voucher_id = ?
                    ORDER BY line_no
                """;
        return jdbc.query(sql, (rs, i) -> new NewEntry(
                rs.getLong("account_id"),
                EntrySide.valueOf(rs.getString("side")),
                rs.getLong("amount"),
                rs.getShort("line_no")
        ), voucherId);
    }

    // 전표 조회용. 계정 코드·이름까지 붙여 line_no 순.
    public List<EntryDetail> findDetailsByVoucherId(long voucherId) {
        String sql = """
                    SELECT e.line_no, a.code, a.name, e.side, e.amount
                    FROM entries e
                    JOIN accounts a ON a.id = e.account_id
                    WHERE e.voucher_id = ?
                    ORDER BY e.line_no
                """;
        return jdbc.query(sql, (rs, i) -> new EntryDetail(
                rs.getShort("line_no"),
                rs.getString("code"),
                rs.getString("name"),
                EntrySide.valueOf(rs.getString("side")),
                rs.getLong("amount")
        ), voucherId);
    }

    public record EntryDetail(short lineNo, String accountCode, String accountName, EntrySide side, long amount) {}

    public record NewEntry(long accountId, EntrySide side, long amount, short lineNo) {}
}

