package com.junhyeok.wonjang.closing;

import com.fasterxml.jackson.databind.JsonNode;
import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// F6 일마감: 스냅샷 저장, 마감 잠금, 스냅샷 기반 잔액.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ClosingApiTest {

    private static final List<String> CODES = List.of("1101", "2101", "3101", "4101", "5101");

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        reset();
        accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("2101", "차입금", AccountType.LIABILITY, "test-user"));
        accountRepository.save(new Account("3101", "자본금", AccountType.EQUITY, "test-user"));
        accountRepository.save(new Account("4101", "매출", AccountType.REVENUE, "test-user"));
        accountRepository.save(new Account("5101", "식비", AccountType.EXPENSE, "test-user"));
    }

    // 마감이 남으면 다른 테스트의 전표가 PERIOD_CLOSED 로 거부된다
    @AfterEach
    void reset() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts, closings RESTART IDENTITY CASCADE");
        jdbc.update("UPDATE ledger_state SET closed_through = NULL");
    }

    @Test
    @DisplayName(AC.AC_19)
    void ac19_closing_savesSnapshotPerAccount() {
        posted(voucher("2026-12-09", "1101", "4101", 10_000));
        posted(voucher("2026-12-10", "5101", "1101", 3_000));
        posted(voucher("2026-12-11", "1101", "4101", 500));    // 마감일 다음 날이라 빠진다

        ResponseEntity<JsonNode> res = close("2026-12-10");

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody().get("closedThrough").asText()).isEqualTo("2026-12-10");
        assertThat(res.getBody().get("accountCount").asInt()).isEqualTo(5);
        assertThat(snapshots("2026-12-10")).containsExactly(
                "1101 10000 3000", "2101 0 0", "3101 0 0", "4101 0 10000", "5101 3000 0");
        assertThat(jdbc.queryForObject(
                "SELECT created_by FROM closings WHERE closed_through = '2026-12-10' AND created_at IS NOT NULL",
                String.class)).isEqualTo("test-user");
    }

    @Test
    @DisplayName(AC.AC_20 + " — 마감 2번, 계정 유형 5개, 여러 기준일")
    void ac20_snapshotBalance_equalsFullSum() {
        seedRandomEntries(500, "2026-10-01", 60);       // 10/1 ~ 11/29, 분개 1,000건
        assertThat(close("2026-10-31").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(close("2026-11-30").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        seedRandomEntries(100, "2026-12-01", 20);       // 마감 뒤 분개 200건

        // 첫 마감 전, 마감 당일, 마감 사이, 마지막 마감 뒤, 전 기간
        for (String asOf : List.of("2026-10-15", "2026-10-31", "2026-11-15", "2026-11-30", "2026-12-10", "2026-12-31")) {
            for (String code : CODES) {
                long expected = fullSum(code, asOf);
                assertThat(balance(code, asOf)).as("%s 잔액 %s", code, asOf).isEqualTo(expected);

                JsonNode ledger = get("/api/accounts/" + id(code) + "/ledger?from=" + LocalDate.parse(asOf).plusDays(1));
                assertThat(ledger.get("openingBalance").asLong()).as("%s 기초 잔액 %s", code, asOf).isEqualTo(expected);
                assertThat(ledger.get("closingBalance").asLong()).isEqualTo(fullSum(code, "9999-12-31"));
            }
        }
    }

    // 스냅샷을 일부러 틀리게 만들어 잔액이 정말 스냅샷에서 출발하는지 본다. 마감 전 기준일은 영향이 없어야 한다.
    @Test
    @DisplayName(AC.AC_20 + " — 마감일 이후 기준일은 스냅샷에서 출발한다")
    void ac20_balanceStartsFromLatestSnapshot() {
        posted(voucher("2026-12-01", "1101", "4101", 10_000));
        close("2026-12-10");
        jdbc.update("UPDATE balance_snapshots SET debit_total = debit_total + 7");

        assertThat(balance("1101", "2026-12-09")).isEqualTo(10_000);
        assertThat(balance("1101", "2026-12-10")).isEqualTo(10_007);
        assertThat(balance("1101", "2026-12-20")).isEqualTo(10_007);
    }

    @Test
    @DisplayName("마감 뒤에도 출금 한도는 같다 — 잔액 전부는 되고 1원 더는 422")
    void withdrawal_afterClosing_checkedAgainstSnapshotBalance() {
        posted(voucher("2026-12-01", "1101", "4101", 10_000));
        close("2026-12-10");
        posted(voucher("2026-12-20", "5101", "1101", 4_000));    // 나중 날짜로 이미 쓴 돈

        ResponseEntity<JsonNode> over = post("/api/vouchers", voucher("2026-12-15", "5101", "1101", 6_001), null);
        assertThat(over.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(over.getBody().get("code").asText()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(over.getBody().get("detail").get("availableBalance").asLong()).isEqualTo(6_000);

        posted(voucher("2026-12-15", "5101", "1101", 6_000));
        assertThat(balance("1101", "2026-12-31")).isZero();
    }

    @Test
    @DisplayName("마감 뒤에 만든 계정은 스냅샷 없이 계산한다")
    void balance_accountCreatedAfterClosing() {
        close("2026-12-10");
        accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET, "test-user"));
        posted(voucher("2026-12-11", "1102", "4101", 5_000));

        assertThat(balance("1102", "2026-12-31")).isEqualTo(5_000);
    }

    @Test
    @DisplayName(AC.AC_21 + " — 마감 당일까지 거부, 다음 날부터 허용. 이체도 같다")
    void ac21_voucherInClosedPeriod_rejectedWith422() {
        accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET, "test-user"));
        posted(voucher("2026-12-01", "1101", "4101", 10_000));
        close("2026-12-10");

        assertPeriodClosed(post("/api/vouchers", voucher("2026-12-09", "1101", "4101", 1), null), "2026-12-09");
        assertPeriodClosed(post("/api/vouchers", voucher("2026-12-10", "1101", "4101", 1), null), "2026-12-10");
        assertPeriodClosed(post("/api/transfers/internal", transfer("2026-12-10"), null), "2026-12-10");
        assertThat(count("vouchers")).isEqualTo(1);

        posted(voucher("2026-12-11", "1101", "4101", 1));
        assertThat(post("/api/transfers/internal", transfer("2026-12-11"), null).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @Test
    @DisplayName(AC.AC_22 + " — 그 사이 마감돼도 재전송은 첫 응답")
    void ac22_retryAfterClosing_returnsFirstResponse() {
        String body = voucher("2026-12-10", "1101", "4101", 10_000);
        ResponseEntity<JsonNode> first = post("/api/vouchers", body, "key-1");
        close("2026-12-10");

        ResponseEntity<JsonNode> second = post("/api/vouchers", body, "key-1");

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(count("vouchers")).isEqualTo(1);
    }

    @Test
    @DisplayName(AC.AC_28 + " — 원본이 마감 기간이어도 역분개 일자가 마감 뒤면 된다")
    void ac28_reversalDate_mustBeAfterClosing() {
        long original = posted(voucher("2026-12-05", "1101", "4101", 10_000));
        close("2026-12-10");

        String path = "/api/vouchers/" + original + "/reverse";
        assertPeriodClosed(post(path, "{\"reverseDate\":\"2026-12-10\"}", null), "2026-12-10");
        assertThat(count("vouchers")).isEqualTo(1);

        // 일자를 생략하면 오늘
        ResponseEntity<JsonNode> res = post(path, "{}", null);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(res.getBody().get("voucherDate").asText()).isEqualTo(LocalDate.now().toString());
        assertThat(balance("1101", "2026-12-10")).isEqualTo(10_000);    // 마감된 잔액은 그대로
    }

    @Test
    @DisplayName("이미 마감된 날짜나 그 전 날짜로 마감하면 409")
    void closing_alreadyClosedDate_rejectedWith409() {
        close("2026-12-10");

        for (String date : List.of("2026-12-10", "2026-12-09")) {
            ResponseEntity<JsonNode> res = close(date);
            assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(res.getBody().get("code").asText()).isEqualTo("ALREADY_CLOSED");
            assertThat(res.getBody().get("detail").get("closedThrough").asText()).isEqualTo("2026-12-10");
        }
        assertThat(count("closings")).isEqualTo(1);
    }

    @Test
    @DisplayName("미래 날짜로 마감하면 422, 날짜가 없으면 422")
    void closing_futureOrMissingDate_rejectedWith422() {
        ResponseEntity<JsonNode> future = close(LocalDate.now().plusDays(2).toString());
        assertThat(future.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(future.getBody().get("code").asText()).isEqualTo("INVALID_CLOSING_DATE");

        ResponseEntity<JsonNode> missing = post("/api/closings", "{}", null);
        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(missing.getBody().get("code").asText()).isEqualTo("VALIDATION_ERROR");

        assertThat(count("closings")).isZero();
        assertThat(count("balance_snapshots")).isZero();
    }

    // ADR-003 마감 경계: 마감일 전표 100건이 들어오는 도중에 그날을 마감한다.
    // 락이 없으면 스냅샷 계산 뒤에 커밋된 전표가 스냅샷에서 빠져, 스냅샷 합과 분개 합이 달라진다.
    @RepeatedTest(10)
    @DisplayName(AC.AC_21 + " — 입력과 마감이 겹쳐도 스냅샷에서 빠지는 전표가 없다")
    void ac21_closingDuringConcurrentPosting_snapshotMissesNothing() throws Exception {
        int threads = 101;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<ResponseEntity<JsonNode>> posts = new ArrayList<>();
        ResponseEntity<JsonNode> closing;
        try {
            List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();
            Future<ResponseEntity<JsonNode>> closingFuture = null;
            for (int i = 0; i < threads; i++) {
                boolean closes = i == threads / 2;
                Future<ResponseEntity<JsonNode>> f = pool.submit(() -> {
                    start.await();
                    return closes ? close("2026-12-10")
                            : post("/api/vouchers", voucher("2026-12-10", "1101", "4101", 1_000), null);
                });
                if (closes) closingFuture = f; else futures.add(f);
            }
            start.countDown();
            for (Future<ResponseEntity<JsonNode>> f : futures) {
                posts.add(f.get(60, TimeUnit.SECONDS));
            }
            closing = closingFuture.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(closing.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long created = posts.stream().filter(r -> r.getStatusCode().equals(HttpStatus.CREATED)).count();
        assertThat(posts).filteredOn(r -> !r.getStatusCode().equals(HttpStatus.CREATED))
                .allSatisfy(r -> assertPeriodClosed(r, "2026-12-10"));
        assertThat(count("vouchers")).isEqualTo((int) created);
        assertThat(snapshots("2026-12-10")).contains(
                "1101 " + created * 1_000 + " 0", "4101 0 " + created * 1_000);
    }

    private static void assertPeriodClosed(ResponseEntity<JsonNode> res, String voucherDate) {
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody().get("code").asText()).isEqualTo("PERIOD_CLOSED");
        assertThat(res.getBody().get("detail").get("voucherDate").asText()).isEqualTo(voucherDate);
        assertThat(res.getBody().get("detail").get("closedThrough").asText()).isEqualTo("2026-12-10");
    }

    // from 부터 days 일에 흩어진 2줄 전표. 계정 유형 5개가 돌아가며 차변·대변에 온다. API 를 거치지 않아 잔액 검사는 없다.
    private void seedRandomEntries(int vouchers, String from, int days) {
        jdbc.update("""
                WITH v AS (
                    INSERT INTO vouchers (voucher_no, voucher_date, created_by)
                    SELECT 'S-' || ? || '-' || n, CAST(? AS DATE) + (n * 7 % ?), 'seed'
                    FROM generate_series(1, ?) n
                    RETURNING id
                )
                INSERT INTO entries (voucher_id, account_id, side, amount, line_no)
                SELECT v.id, 1 + (v.id + line * (1 + v.id / 5 % 4)) % 5,
                       CASE line WHEN 0 THEN 'DEBIT' ELSE 'CREDIT' END, 1000 + v.id * 13, line + 1
                FROM v, generate_series(0, 1) line
                """, from.substring(5), from, days, vouchers);
    }

    // 스냅샷을 쓰지 않는 기준값
    private long fullSum(String code, String asOf) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN (e.side = 'DEBIT') = (a.type IN ('ASSET', 'EXPENSE'))
                                         THEN e.amount ELSE -e.amount END), 0)
                FROM entries e
                JOIN vouchers v ON v.id = e.voucher_id
                JOIN accounts a ON a.id = e.account_id
                WHERE a.code = ? AND v.voucher_date <= CAST(? AS DATE)
                """, Long.class, code, asOf);
    }

    // "코드 차변누계 대변누계", 코드 순
    private List<String> snapshots(String asOfDate) {
        return jdbc.queryForList("""
                SELECT a.code || ' ' || s.debit_total || ' ' || s.credit_total
                FROM balance_snapshots s JOIN accounts a ON a.id = s.account_id
                WHERE s.as_of_date = CAST(? AS DATE)
                ORDER BY a.code
                """, String.class, asOfDate);
    }

    private static String voucher(String date, String debitCode, String creditCode, long amount) {
        return """
                {"voucherDate":"%s","entries":[
                  {"accountCode":"%s","side":"DEBIT","amount":%d},
                  {"accountCode":"%s","side":"CREDIT","amount":%d}]}
                """.formatted(date, debitCode, amount, creditCode, amount);
    }

    private static String transfer(String date) {
        return """
                {"transferDate":"%s","fromAccountCode":"1101","toAccountCode":"1102","amount":1000}
                """.formatted(date);
    }

    private long posted(String voucher) {
        ResponseEntity<JsonNode> res = post("/api/vouchers", voucher, null);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return res.getBody().get("id").asLong();
    }

    private ResponseEntity<JsonNode> close(String date) {
        return post("/api/closings", "{\"closingDate\":\"%s\"}".formatted(date), null);
    }

    private ResponseEntity<JsonNode> post(String path, String body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode get(String path) {
        return restTemplate.getForObject(path, JsonNode.class);
    }

    private long balance(String code, String asOf) {
        return get("/api/accounts/" + id(code) + "/balance?asOf=" + asOf).get("balance").asLong();
    }

    private long id(String code) {
        return accountRepository.findByCode(code).orElseThrow().getId();
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
