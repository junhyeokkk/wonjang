package com.junhyeok.wonjang.voucher;

import com.fasterxml.jackson.databind.JsonNode;
import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

// 자산 계정 잔액이 음수가 되는 전표·역분개는 거절한다 (ADR-003).
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class VoucherBalanceApiTest {

    private static final String DATE = "2026-12-10";

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts RESTART IDENTITY CASCADE");
        accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("2101", "차입금", AccountType.LIABILITY, "test-user"));
        accountRepository.save(new Account("4001", "매출", AccountType.REVENUE, "test-user"));
        accountRepository.save(new Account("4002", "이자수익", AccountType.REVENUE, "test-user"));
        accountRepository.save(new Account("5001", "식비", AccountType.EXPENSE, "test-user"));
    }

    @Test
    @DisplayName("전표 출금이 잔액보다 1원이라도 많으면 422, 잔액 전부는 된다")
    void voucher_insufficientBalance_rejectedWith422() {
        posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));

        assertInsufficient(post(voucher(debit("5001", 10_001), credit("1101", 10_001))), "1101", 10_000, 10_001);
        assertThat(count("vouchers")).isEqualTo(1);
        assertThat(count("entries")).isEqualTo(2);

        posted(voucher(debit("5001", 10_000), credit("1101", 10_000)));
        assertThat(balance("1101")).isZero();
    }

    @Test
    @DisplayName("같은 계정이 여러 줄이면 합쳐서 검사한다")
    void voucher_sameAccountMultipleLines_checkedByNetAmount() {
        // 잔액 0 이지만 들어온 돈 안에서 나가므로 허용
        posted(voucher(debit("1101", 10_000), credit("1101", 3_000), debit("5001", 3_000), credit("4001", 10_000)));
        assertThat(balance("1101")).isEqualTo(7_000);

        // 한 줄씩은 잔액 안이지만 합치면 넘는다
        assertInsufficient(post(voucher(debit("5001", 8_000), credit("1101", 4_000), credit("1101", 4_000))),
                "1101", 7_000, 8_000);
    }

    @Test
    @DisplayName("자산 계정 여러 개를 줄일 때 하나만 모자라도 전표 전체를 거절한다")
    void voucher_oneOfTwoAssetsShort_rejectsWholeVoucher() {
        posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        posted(voucher(debit("1102", 1_000), credit("4001", 1_000)));

        assertInsufficient(post(voucher(debit("5001", 7_000), credit("1101", 5_000), credit("1102", 2_000))),
                "1102", 1_000, 2_000);
        assertThat(balance("1101")).isEqualTo(10_000);
        assertThat(balance("1102")).isEqualTo(1_000);
    }

    @Test
    @DisplayName("자산이 아닌 계정은 잔액을 검사하지 않는다")
    void voucher_nonAssetAccounts_notChecked() {
        posted(voucher(debit("4001", 10_000), credit("4002", 10_000)));     // 매출 잔액이 음수
        posted(voucher(debit("5001", 10_000), credit("2101", 10_000)));     // 외상 지출
        posted(voucher(debit("4001", 10_000), credit("5001", 20_000), debit("2101", 10_000)));
    }

    @Test
    @DisplayName(AC.AC_22 + " — 첫 전표로 잔액이 바닥나도 재전송은 첫 응답")
    void ac22_voucherRetryAfterBalanceDrained_returnsFirstResponse() {
        posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        String spend = voucher(debit("5001", 10_000), credit("1101", 10_000));

        ResponseEntity<JsonNode> first = request("/api/vouchers", spend, "spend-1");
        ResponseEntity<JsonNode> second = request("/api/vouchers", spend, "spend-1");

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(count("vouchers")).isEqualTo(2);
    }

    @Test
    @DisplayName("이미 쓴 입금을 역분개하면 422, 원본은 역분개되지 않은 채 남는다")
    void reverse_spentDeposit_rejectedWith422() {
        long deposit = posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        posted(voucher(debit("5001", 4_000), credit("1101", 4_000)));

        assertInsufficient(reverse(deposit), "1101", 6_000, 10_000);
        assertThat(count("vouchers")).isEqualTo(2);
    }

    @Test
    @DisplayName("이미 쓴 입금 정정 ① 바른 입금을 먼저 넣으면 틀린 입금을 역분개할 수 있다")
    void reverse_spentDeposit_afterPostingCorrectDeposit_succeeds() {
        long wrong = posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));    // 이자수익인데 매출로 적음
        posted(voucher(debit("5001", 4_000), credit("1101", 4_000)));

        posted(voucher(debit("1101", 10_000), credit("4002", 10_000)));
        assertThat(reverse(wrong).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        assertThat(balance("1101")).isEqualTo(6_000);
        assertThat(balance("4001")).isZero();
        assertThat(balance("4002")).isEqualTo(10_000);
    }

    @Test
    @DisplayName("이미 쓴 입금 정정 ② 지출을 먼저 역분개하면 입금도 역분개할 수 있다")
    void reverse_spentDeposit_afterReversingSpend_succeeds() {
        long deposit = posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        long spend = posted(voucher(debit("5001", 4_000), credit("1101", 4_000)));

        assertThat(reverse(spend).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(reverse(deposit).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balance("1101")).isZero();
    }

    @Test
    @DisplayName("이체를 역분개할 때 받은 계좌가 이미 썼으면 422")
    void reverse_transferSpentByReceiver_rejectedWith422() {
        posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        ResponseEntity<JsonNode> transfer = request("/api/transfers/internal", """
                {"transferDate":"%s","fromAccountCode":"1101","toAccountCode":"1102","amount":10000}
                """.formatted(DATE), null);
        posted(voucher(debit("5001", 1), credit("1102", 1)));

        assertInsufficient(reverse(transfer.getBody().get("id").asLong()), "1102", 9_999, 10_000);
    }

    @Test
    @DisplayName(AC.AC_15 + " — 잔액이 없어도 잔액 부족이 아니라 409")
    void ac15_doubleReverseWithNoBalance_rejectedWith409() {
        long deposit = posted(voucher(debit("1101", 10_000), credit("4001", 10_000)));
        reverse(deposit);

        ResponseEntity<JsonNode> res = reverse(deposit);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody().get("code").asText()).isEqualTo("ALREADY_REVERSED");
    }

    private void assertInsufficient(ResponseEntity<JsonNode> res, String code, long available, long amount) {
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody().get("code").asText()).isEqualTo("INSUFFICIENT_BALANCE");
        JsonNode detail = res.getBody().get("detail");
        assertThat(detail.get("accountCode").asText()).isEqualTo(code);
        assertThat(detail.get("availableBalance").asLong()).isEqualTo(available);
        assertThat(detail.get("amount").asLong()).isEqualTo(amount);
    }

    private static String debit(String code, long amount) {
        return "{\"accountCode\":\"%s\",\"side\":\"DEBIT\",\"amount\":%d}".formatted(code, amount);
    }

    private static String credit(String code, long amount) {
        return "{\"accountCode\":\"%s\",\"side\":\"CREDIT\",\"amount\":%d}".formatted(code, amount);
    }

    private static String voucher(String... entries) {
        return "{\"voucherDate\":\"%s\",\"entries\":[%s]}".formatted(DATE, String.join(",", entries));
    }

    private long posted(String body) {
        ResponseEntity<JsonNode> res = post(body);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody().get("id").asLong();
    }

    private ResponseEntity<JsonNode> post(String body) {
        return request("/api/vouchers", body, null);
    }

    private ResponseEntity<JsonNode> reverse(long voucherId) {
        return request("/api/vouchers/" + voucherId + "/reverse", "{\"reverseDate\":\"%s\"}".formatted(DATE), null);
    }

    private ResponseEntity<JsonNode> request(String path, String body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private long balance(String code) {
        Long id = accountRepository.findByCode(code).orElseThrow().getId();
        return restTemplate.getForObject("/api/accounts/" + id + "/balance", JsonNode.class).get("balance").asLong();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
