package com.junhyeok.wonjang.voucher.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Optional;

@Repository
public class VoucherJdbcRepository {

    private final JdbcTemplate jdbc;

    public VoucherJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 전표 헤더 INSERT. 같은 idempotency_key 가 이미 있으면 넣지 않고 empty.
    // 같은 키의 다른 트랜잭션이 진행 중이면 UNIQUE 인덱스에서 그 커밋/롤백을 기다린다.
    // JPA save() 는 UNIQUE 위반 시 트랜잭션이 깨져 첫 전표를 다시 조회할 수 없어 ON CONFLICT 를 쓴다.
    // 키가 NULL 이면 충돌이 없으므로 항상 들어간다.
    public Optional<Long> insertUnlessKeyExists(NewVoucher v) {
        String sql = """
                    INSERT INTO vouchers
                        (voucher_no, voucher_date, description, idempotency_key, request_hash, created_by)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (idempotency_key) DO NOTHING
                    RETURNING id
                """;
        return jdbc.query(sql, (rs, i) -> rs.getLong("id"),
                v.voucherNo(), v.voucherDate(), v.description(),
                v.idempotencyKey(), v.requestHash(), v.createdBy()
        ).stream().findFirst();
    }

    // 전표와 분개는 저장 후 바뀌지 않으므로 첫 응답을 여기서 그대로 복원할 수 있다.
    public Optional<KeyedVoucher> findByIdempotencyKey(String idempotencyKey) {
        String sql = """
                    SELECT v.id, v.voucher_no, v.voucher_date, v.request_hash,
                           COALESCE(SUM(e.amount) FILTER (WHERE e.side = 'DEBIT'),  0) AS debit_total,
                           COALESCE(SUM(e.amount) FILTER (WHERE e.side = 'CREDIT'), 0) AS credit_total
                    FROM vouchers v
                    JOIN entries e ON e.voucher_id = v.id
                    WHERE v.idempotency_key = ?
                    GROUP BY v.id
                """;
        return jdbc.query(sql, (rs, i) -> new KeyedVoucher(
                rs.getLong("id"),
                rs.getString("voucher_no"),
                rs.getObject("voucher_date", LocalDate.class),
                rs.getString("request_hash"),
                rs.getLong("debit_total"),
                rs.getLong("credit_total")
        ), idempotencyKey).stream().findFirst();
    }

    public void updateVoucherNo(long id, String voucherNo) {
        jdbc.update("UPDATE vouchers SET voucher_no = ? WHERE id = ?", voucherNo, id);
    }

    public record NewVoucher(String voucherNo, LocalDate voucherDate, String description,
                             String idempotencyKey, String requestHash, String createdBy) {}

    public record KeyedVoucher(long id, String voucherNo, LocalDate voucherDate, String requestHash,
                               long debitTotal, long creditTotal) {}
}
