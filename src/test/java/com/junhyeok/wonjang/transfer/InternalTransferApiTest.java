package com.junhyeok.wonjang.transfer;

import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.voucher.application.VoucherResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class InternalTransferApiTest {

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts RESTART IDENTITY CASCADE");
        accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET));
        accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET));
        accountRepository.save(new Account("4001", "매출", AccountType.REVENUE));
    }

    @Test
    @DisplayName(AC.AC_29)
    void ac29_internalTransfer_createsOneVoucherWithTwoEntries() {
        ResponseEntity<VoucherResponse> res = post(null, body("1101", "1102", "30000"), VoucherResponse.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody().voucherNo()).matches("V-20261228-\\d{6}");
        assertThat(res.getBody().debitTotal()).isEqualTo(30_000L);
        assertThat(res.getBody().creditTotal()).isEqualTo(30_000L);

        assertThat(count("vouchers")).isEqualTo(1);
        List<String> entries = jdbc.query("""
                SELECT a.code, e.side, e.amount, e.voucher_id
                FROM entries e JOIN accounts a ON a.id = e.account_id
                ORDER BY a.code
                """, (rs, i) -> rs.getString("code") + " " + rs.getString("side") + " "
                + rs.getLong("amount") + " " + rs.getLong("voucher_id"));
        long voucherId = res.getBody().id();
        assertThat(entries).containsExactly(
                "1101 CREDIT 30000 " + voucherId,
                "1102 DEBIT 30000 " + voucherId);
        assertThat(jdbc.queryForObject("SELECT created_by FROM vouchers", String.class)).isEqualTo("test-user");
    }

    @Test
    @DisplayName("같은 계좌로 이체하면 422")
    void transfer_sameAccount_rejectedWith422() {
        assertRejected(body("1101", "1101", "30000"), HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TRANSFER_ACCOUNT");
    }

    @Test
    @DisplayName("자산 계정이 아니면 출금·입금 어느 쪽이든 422")
    void transfer_nonAssetAccount_rejectedWith422() {
        assertRejected(body("4001", "1101", "30000"), HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TRANSFER_ACCOUNT");
        assertRejected(body("1101", "4001", "30000"), HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TRANSFER_ACCOUNT");
    }

    @Test
    @DisplayName("없는 계좌면 404")
    void transfer_unknownAccount_rejectedWith404() {
        assertRejected(body("1101", "9999", "30000"), HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND");
    }

    @Test
    @DisplayName(AC.AC_09 + " — 이체")
    void ac09_transferToInactiveAccount_rejectedWith422() {
        jdbc.update("UPDATE accounts SET active = false WHERE code = '1102'");

        assertRejected(body("1101", "1102", "30000"), HttpStatus.UNPROCESSABLE_ENTITY, "ACCOUNT_INACTIVE");
    }

    @Test
    @DisplayName(AC.AC_08 + " — 이체 (0, 음수, 소수)")
    void ac08_transferInvalidAmount_rejectedWith422() {
        assertRejected(body("1101", "1102", "0"), HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR");
        assertRejected(body("1101", "1102", "-1"), HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR");
        assertRejected(body("1101", "1102", "100.5"), HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_AMOUNT");
    }

    @Test
    @DisplayName(AC.AC_22 + " — 이체")
    void ac22_transferSameKeyTwice_createsOneVoucher() {
        ResponseEntity<String> first = post("transfer-1", body("1101", "1102", "30000"), String.class);
        ResponseEntity<String> second = post("transfer-1", body("1101", "1102", "30000"), String.class);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(count("vouchers")).isEqualTo(1);
    }

    @Test
    @DisplayName(AC.AC_23 + " — 이체 방향만 바뀌어도 다른 본문")
    void ac23_transferSameKeyReversedDirection_rejectedWith422() {
        post("transfer-1", body("1101", "1102", "30000"), String.class);

        ResponseEntity<String> res = post("transfer-1", body("1102", "1101", "30000"), String.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).contains("IDEMPOTENCY_CONFLICT");
        assertThat(count("vouchers")).isEqualTo(1);
    }

    private void assertRejected(String body, HttpStatus status, String code) {
        ResponseEntity<String> res = post(null, body, String.class);
        assertThat(res.getStatusCode()).isEqualTo(status);
        assertThat(res.getBody()).contains(code);
        assertThat(count("vouchers")).isZero();
        assertThat(count("entries")).isZero();
    }

    private static String body(String from, String to, String amount) {
        return """
                {"transferDate":"2026-12-28","fromAccountCode":"%s","toAccountCode":"%s","amount":%s}
                """.formatted(from, to, amount);
    }

    private <T> ResponseEntity<T> post(String key, String body, Class<T> type) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return restTemplate.exchange(
                "/api/transfers/internal", HttpMethod.POST, new HttpEntity<>(body, headers), type);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
