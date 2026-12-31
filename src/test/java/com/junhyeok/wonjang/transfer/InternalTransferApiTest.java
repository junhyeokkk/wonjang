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
        accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("4001", "매출", AccountType.REVENUE, "test-user"));
        deposit("1101", 100_000, "2026-12-01");     // 전표 1건. 아래 count 는 이 뒤에 늘어난 것만 센다
    }

    @Test
    @DisplayName(AC.AC_29)
    void ac29_internalTransfer_createsOneVoucherWithTwoEntries() {
        ResponseEntity<VoucherResponse> res = post(null, body("1101", "1102", "30000"), VoucherResponse.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody().voucherNo()).matches("V-20261228-\\d{6}");
        assertThat(res.getBody().debitTotal()).isEqualTo(30_000L);
        assertThat(res.getBody().creditTotal()).isEqualTo(30_000L);

        assertThat(transferCount()).isEqualTo(1);
        List<String> entries = jdbc.query("""
                SELECT a.code, e.side, e.amount, e.voucher_id
                FROM entries e JOIN accounts a ON a.id = e.account_id
                WHERE e.voucher_id > 1
                ORDER BY a.code
                """, (rs, i) -> rs.getString("code") + " " + rs.getString("side") + " "
                + rs.getLong("amount") + " " + rs.getLong("voucher_id"));
        long voucherId = res.getBody().id();
        assertThat(entries).containsExactly(
                "1101 CREDIT 30000 " + voucherId,
                "1102 DEBIT 30000 " + voucherId);
        assertThat(jdbc.queryForObject("SELECT created_by FROM vouchers WHERE id = ?", String.class, voucherId)).isEqualTo("test-user");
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
        assertThat(transferCount()).isEqualTo(1);
    }

    @Test
    @DisplayName(AC.AC_22 + " — 첫 이체로 잔액이 바닥나도 재전송은 첫 응답")
    void ac22_transferRetryAfterBalanceDrained_returnsFirstResponse() {
        ResponseEntity<String> first = post("transfer-1", body("1101", "1102", "100000"), String.class);
        ResponseEntity<String> second = post("transfer-1", body("1101", "1102", "100000"), String.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(transferCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("잔액보다 1원이라도 많으면 422, 잔액 전부는 이체된다")
    void transfer_insufficientBalance_rejectedWith422() {
        assertRejected(body("1101", "1102", "100001"), HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_BALANCE");
        assertRejected(body("1102", "1101", "1"), HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_BALANCE");

        assertThat(post(null, body("1101", "1102", "100000"), String.class).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @Test
    @DisplayName("이체일 뒤에 들어올 돈은 잔액으로 치지 않는다")
    void transfer_depositAfterTransferDate_notCounted() {
        deposit("1102", 50_000, "2026-12-29");

        ResponseEntity<String> res = post(null, body("1102", "1101", "50000"), String.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).contains("INSUFFICIENT_BALANCE").contains("\"availableBalance\":0");
    }

    @Test
    @DisplayName("과거 날짜로 이체해도 그 뒤에 이미 쓴 돈은 다시 못 쓴다")
    void transfer_backdated_cannotSpendMoneyAlreadySpentLater() {
        post(null, body("1101", "1102", "80000"), String.class);    // 12-28 이체 뒤 잔액 20,000

        ResponseEntity<String> res = post(null,
                body("1101", "1102", "20001").replace("2026-12-28", "2026-12-10"), String.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).contains("INSUFFICIENT_BALANCE").contains("\"availableBalance\":20000");
    }

    @Test
    @DisplayName(AC.AC_23 + " — 이체 방향만 바뀌어도 다른 본문")
    void ac23_transferSameKeyReversedDirection_rejectedWith422() {
        post("transfer-1", body("1101", "1102", "30000"), String.class);

        ResponseEntity<String> res = post("transfer-1", body("1102", "1101", "30000"), String.class);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).contains("IDEMPOTENCY_CONFLICT");
        assertThat(transferCount()).isEqualTo(1);
    }

    private void assertRejected(String body, HttpStatus status, String code) {
        ResponseEntity<String> res = post(null, body, String.class);
        assertThat(res.getStatusCode()).isEqualTo(status);
        assertThat(res.getBody()).contains(code);
        assertThat(transferCount()).isZero();
        assertThat(count("entries")).isEqualTo(2);      // 처음 입금 전표의 분개뿐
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

    // 매출 입금 전표로 계좌 잔액을 만든다
    private void deposit(String code, long amount, String date) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = """
                {"voucherDate":"%s","entries":[
                  {"accountCode":"%s","side":"DEBIT","amount":%d},
                  {"accountCode":"4001","side":"CREDIT","amount":%d}]}
                """.formatted(date, code, amount, amount);
        assertThat(restTemplate.exchange("/api/vouchers", HttpMethod.POST, new HttpEntity<>(body, headers),
                String.class).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    private int transferCount() {
        return count("vouchers") - 1;
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
