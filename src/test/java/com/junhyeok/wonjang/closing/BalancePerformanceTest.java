package com.junhyeok.wonjang.closing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

// 스냅샷 전/후 응답 시간 측정 (Notion 06). 평소에는 건너뛴다.
//   PERF=1 ./gradlew test --tests "*.BalancePerformanceTest" -i | grep '\[perf\]'
@EnabledIfEnvironmentVariable(named = "PERF", matches = "1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class BalancePerformanceTest {

    private static final int REQUESTS = 100;

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private JdbcTemplate jdbc;

    // 분개 10만 건(전표 5만 건), 계정 20개, 2025-12-21 부터 1년. 계정 1개당 약 5,000건.
    // 1~10 번은 자산이고 차변에만, 11~20 번은 매출이고 대변에만 온다.
    @BeforeEach
    void seed() {
        reset();
        jdbc.update("""
                INSERT INTO accounts (code, name, type, created_by)
                SELECT CAST(1000 + n AS TEXT), '계정' || n, CASE WHEN n <= 10 THEN 'ASSET' ELSE 'REVENUE' END, 'seed'
                FROM generate_series(1, 20) n
                """);
        jdbc.update("""
                WITH v AS (
                    INSERT INTO vouchers (voucher_no, voucher_date, created_by)
                    SELECT 'P-' || n, DATE '2025-12-21' + n * 7 % 365, 'seed' FROM generate_series(1, 50000) n
                    RETURNING id
                )
                INSERT INTO entries (voucher_id, account_id, side, amount, line_no)
                SELECT v.id, 1 + v.id * 31 % 10 + line * 10, CASE line WHEN 0 THEN 'DEBIT' ELSE 'CREDIT' END, 1000, line + 1
                FROM v, generate_series(0, 1) line
                """);
        jdbc.execute("ANALYZE");
    }

    @AfterEach
    void reset() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts, closings RESTART IDENTITY CASCADE");
        jdbc.update("UPDATE ledger_state SET closed_through = NULL");
    }

    @Test
    void measureBalanceAndWithdrawal_beforeAndAfterClosing() {
        measure("마감 전");

        LocalDate lastDay = null;
        for (int month = 0; month < 12; month++) {
            lastDay = LocalDate.of(2026, 1, 1).plusMonths(month).minusDays(1);     // 2025-12 ~ 2026-11 월말
            long started = System.nanoTime();
            assertThat(post("/api/closings", "{\"closingDate\":\"%s\"}".formatted(lastDay))).isEqualTo(HttpStatus.CREATED);
            print("마감 " + lastDay, (System.nanoTime() - started) / 1e6);
        }
        jdbc.execute("ANALYZE");

        measure("마감 후");
    }

    private void measure(String label) {
        String balance = "/api/accounts/1/balance?asOf=2026-12-20";
        String withdrawal = """
                {"voucherDate":"2026-12-20","entries":[
                  {"accountCode":"1011","side":"DEBIT","amount":1},
                  {"accountCode":"1001","side":"CREDIT","amount":1}]}
                """;
        time(label + " 잔액 조회", () -> assertThat(restTemplate.getForEntity(balance, String.class).getStatusCode())
                .isEqualTo(HttpStatus.OK));
        time(label + " 출금 전표", () -> assertThat(post("/api/vouchers", withdrawal)).isEqualTo(HttpStatus.CREATED));
    }

    private static void time(String label, Runnable request) {
        for (int i = 0; i < REQUESTS; i++) request.run();      // 워밍업
        double[] ms = new double[REQUESTS];
        for (int i = 0; i < REQUESTS; i++) {
            long started = System.nanoTime();
            request.run();
            ms[i] = (System.nanoTime() - started) / 1e6;
        }
        print(label + " 평균", Arrays.stream(ms).average().orElseThrow());
        Arrays.sort(ms);
        print(label + " p95", ms[(int) (REQUESTS * 0.95) - 1]);
    }

    private static void print(String label, double ms) {
        System.out.printf("[perf] %s: %.1f ms%n", label, ms);
    }

    private HttpStatusCode post(String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "perf");
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class).getStatusCode();
    }
}
