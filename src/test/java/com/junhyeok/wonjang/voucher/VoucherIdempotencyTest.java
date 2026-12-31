package com.junhyeok.wonjang.voucher;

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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// F7 멱등성. 본문 비교가 핵심이라 DTO 대신 JSON 문자열을 그대로 보낸다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class VoucherIdempotencyTest {

    private static final String KEY = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts RESTART IDENTITY CASCADE");
        accountRepository.save(new Account("1101", "현금", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("4001", "매출", AccountType.REVENUE, "test-user"));
    }

    @Test
    @DisplayName(AC.AC_22)
    void ac22_sameKeyTwice_returnsFirstResponseAndOneVoucher() {
        ResponseEntity<String> first = post(KEY, body(10_000, 10_000));
        ResponseEntity<String> second = post(KEY, body(10_000, 10_000));

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(count("vouchers")).isEqualTo(1);
        assertThat(count("entries")).isEqualTo(2);
    }

    @Test
    @DisplayName(AC.AC_22 + " — 100 스레드 동시 요청")
    void ac22_sameKeyConcurrently_createsOneVoucher() throws Exception {
        int threads = 100;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return post(KEY, body(10_000, 10_000));
                }));
            }
            start.countDown();

            List<ResponseEntity<String>> responses = new ArrayList<>();
            for (Future<ResponseEntity<String>> f : futures) {
                responses.add(f.get(60, TimeUnit.SECONDS));
            }

            assertThat(responses).allMatch(r -> r.getStatusCode() == HttpStatus.CREATED);
            assertThat(responses).extracting(ResponseEntity::getBody).containsOnly(responses.get(0).getBody());
            assertThat(count("vouchers")).isEqualTo(1);
            assertThat(count("entries")).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName(AC.AC_22 + " — 그 사이 계정이 비활성화돼도 첫 응답")
    void ac22_accountDeactivatedBetween_stillReturnsFirstResponse() {
        ResponseEntity<String> first = post(KEY, body(10_000, 10_000));
        jdbc.update("UPDATE accounts SET active = false");

        ResponseEntity<String> second = post(KEY, body(10_000, 10_000));

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getBody()).isEqualTo(first.getBody());
    }

    @Test
    @DisplayName(AC.AC_23)
    void ac23_sameKeyDifferentBody_rejectedWith422() {
        post(KEY, body(10_000, 10_000));

        ResponseEntity<String> res = post(KEY, body(20_000, 20_000));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(res.getBody()).contains("IDEMPOTENCY_CONFLICT");
        assertThat(count("vouchers")).isEqualTo(1);
    }

    @Test
    @DisplayName("실패한 요청은 키를 소모하지 않는다")
    void idempotency_failedRequest_doesNotConsumeKey() {
        assertThat(post(KEY, body(10_000, 9_000)).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        assertThat(post(KEY, body(10_000, 10_000)).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    @DisplayName("키가 없으면 요청마다 전표가 생긴다")
    void idempotency_withoutKey_createsVoucherEachTime() {
        post(null, body(10_000, 10_000));
        post(null, body(10_000, 10_000));

        assertThat(count("vouchers")).isEqualTo(2);
    }

    @Test
    @DisplayName("키가 64자를 넘으면 400")
    void idempotency_tooLongKey_rejectedWith400() {
        assertThat(post("k".repeat(64), body(10_000, 10_000)).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<String> res = post("k".repeat(65), body(10_000, 10_000));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody()).contains("INVALID_PARAMETER");
        assertThat(count("vouchers")).isEqualTo(1);
    }

    private static String body(long debit, long credit) {
        return """
                {"voucherDate":"2026-10-23","description":"현금 매출","entries":[
                  {"accountCode":"1101","side":"DEBIT","amount":%d},
                  {"accountCode":"4001","side":"CREDIT","amount":%d}]}
                """.formatted(debit, credit);
    }

    private ResponseEntity<String> post(String key, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return restTemplate.exchange("/api/vouchers", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }

    private int count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
