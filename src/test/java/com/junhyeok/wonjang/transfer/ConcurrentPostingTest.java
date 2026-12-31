package com.junhyeok.wonjang.transfer;

import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.ledger.application.BalanceResponse;
import com.junhyeok.wonjang.trialbalance.application.TrialBalanceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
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
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

// ADR-003 검증: 같은 계정에 동시에 써도 금액이 어긋나지 않고, 동시 출금이 잔액을 넘지 못한다. 테스트 전략(Notion 06)대로 10회 반복.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ConcurrentPostingTest {

    private static final int THREADS = 100;
    private static final long OPENING = 1_000_000L;

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    private long accountA;
    private long accountB;

    // 두 계좌에 각각 100만 원을 넣고 시작한다 (전표 2건)
    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts RESTART IDENTITY CASCADE");
        accountA = accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET, "test-user")).getId();
        accountB = accountRepository.save(new Account("1102", "신한은행", AccountType.ASSET, "test-user")).getId();
        accountRepository.save(new Account("3001", "자본금", AccountType.EQUITY, "test-user"));
        assertThat(post("/api/vouchers", voucher("1101", "3001", OPENING))).isEqualTo(HttpStatus.CREATED);
        assertThat(post("/api/vouchers", voucher("1102", "3001", OPENING))).isEqualTo(HttpStatus.CREATED);
    }

    @RepeatedTest(10)
    @DisplayName(AC.AC_24)
    void ac24_100ConcurrentVouchers_trialBalanceStaysBalanced() throws Exception {
        List<HttpStatusCode> statuses = runConcurrently(i ->
                post("/api/vouchers", voucher("1101", "3001", 1_000L + i)));

        assertThat(statuses).hasSize(THREADS).containsOnly(HttpStatus.CREATED);
        assertThat(balance(accountA)).isEqualTo(OPENING + sum(0, 1));
        assertLedgerIntact(THREADS);
    }

    // 짝수 번째는 A→B, 홀수 번째는 B→A. 방향을 섞어야 계정 락을 엇갈려 잡는 교착도 드러난다.
    @RepeatedTest(10)
    @DisplayName(AC.AC_30)
    void ac30_100ConcurrentTransfers_keepBalanceSumAndTrialBalance() throws Exception {
        List<HttpStatusCode> statuses = runConcurrently(i -> i % 2 == 0
                ? post("/api/transfers/internal", transfer("1101", "1102", 1_000L + i))
                : post("/api/transfers/internal", transfer("1102", "1101", 1_000L + i)));

        assertThat(statuses).hasSize(THREADS).containsOnly(HttpStatus.CREATED);
        long netAtoB = sum(0, 2) - sum(1, 2);
        assertThat(balance(accountA)).isEqualTo(OPENING - netAtoB);
        assertThat(balance(accountB)).isEqualTo(OPENING + netAtoB);
        assertThat(balance(accountA) + balance(accountB)).isEqualTo(2 * OPENING);
        assertLedgerIntact(THREADS);
    }

    // 잔액은 50건 치뿐인데 100건이 동시에 출금한다. 락이 없으면 50건 넘게 통과해 잔액이 음수가 된다.
    @RepeatedTest(10)
    @DisplayName("동시 출금 100건 — 잔액만큼 50건만 성공, 나머지는 422")
    void transfer_concurrentWithdrawals_neverOverdraw() throws Exception {
        long amount = OPENING / 50;
        List<HttpStatusCode> statuses = runConcurrently(i ->
                post("/api/transfers/internal", transfer("1101", "1102", amount)));

        assertThat(statuses).filteredOn(s -> s.equals(HttpStatus.CREATED)).hasSize(50);
        assertThat(statuses).filteredOn(s -> s.equals(HttpStatus.UNPROCESSABLE_ENTITY)).hasSize(50);
        assertThat(balance(accountA)).isZero();
        assertThat(balance(accountB)).isEqualTo(2 * OPENING);
        assertLedgerIntact(50);
    }

    @RepeatedTest(10)
    @DisplayName(AC.AC_22 + " — 잔액 전부를 같은 키로 동시 이체해도 전부 첫 응답")
    void ac22_sameKeyConcurrentTransfers_createOneVoucher() throws Exception {
        List<HttpStatusCode> statuses = runConcurrently(i ->
                post("/api/transfers/internal", transfer("1101", "1102", OPENING), "transfer-1"));

        assertThat(statuses).hasSize(THREADS).containsOnly(HttpStatus.CREATED);
        assertThat(balance(accountA)).isZero();
        assertLedgerIntact(1);
    }

    // 한 전표가 두 계좌를 같이 줄이고, 분개 순서는 번갈아 뒤집는다. 여기에 양방향 이체를 섞는다.
    // 계정을 분개 순서대로 잠그면 교착이 나는 조합이다.
    @RepeatedTest(10)
    @DisplayName("두 계좌를 줄이는 전표 + 양방향 이체 동시 100건 — 교착 없이 전부 성공")
    void posting_multiAccountWithdrawals_noDeadlock() throws Exception {
        List<HttpStatusCode> statuses = runConcurrently(i -> switch (i % 4) {
            case 0 -> post("/api/vouchers", splitWithdrawal("1101", "1102", 1_000));
            case 1 -> post("/api/vouchers", splitWithdrawal("1102", "1101", 1_000));
            case 2 -> post("/api/transfers/internal", transfer("1101", "1102", 1_000));
            default -> post("/api/transfers/internal", transfer("1102", "1101", 1_000));
        });

        assertThat(statuses).hasSize(THREADS).containsOnly(HttpStatus.CREATED);
        assertThat(balance(accountA)).isEqualTo(OPENING - 50 * 1_000);
        assertThat(balance(accountB)).isEqualTo(OPENING - 50 * 1_000);
        assertLedgerIntact(THREADS, 50);
    }

    // 같은 잔액을 전표, 이체, 입금 역분개가 동시에 노린다. 어느 경로가 이기든 잔액은 음수가 되지 않는다.
    @RepeatedTest(10)
    @DisplayName("전표·이체·역분개 동시 출금 — 잔액을 넘지 않는다")
    void posting_mixedWithdrawals_neverOverdraw() throws Exception {
        long amount = OPENING / 50;     // 50건 치 잔액. 역분개(전표 1)는 잔액 전부가 필요하다
        List<HttpStatusCode> statuses = runConcurrently(i -> switch (i % 10) {
            case 0 -> post("/api/vouchers/1/reverse", "{\"reverseDate\":\"2026-12-28\"}");
            case 1, 2, 3, 4 -> post("/api/vouchers", voucher("3001", "1101", amount));
            default -> post("/api/transfers/internal", transfer("1101", "1102", amount));
        });

        int created = (int) statuses.stream().filter(HttpStatus.CREATED::equals).count();
        assertThat(statuses).allMatch(s -> s.is2xxSuccessful() || s.equals(HttpStatus.UNPROCESSABLE_ENTITY)
                || s.equals(HttpStatus.CONFLICT));      // 409: 역분개가 이긴 뒤의 나머지 역분개
        assertThat(created).isIn(1, 50);                // 역분개 1건이 다 가져가거나, 출금 50건이 나눠 갖거나
        assertThat(balance(accountA)).isZero();
        assertLedgerIntact(created);
    }

    private void assertLedgerIntact(int postedVouchers) {
        assertLedgerIntact(postedVouchers, 0);
    }

    // threeLineVouchers: 분개가 3줄인 전표 수 (나머지는 2줄)
    private void assertLedgerIntact(int postedVouchers, int threeLineVouchers) {
        int expectedVouchers = postedVouchers + 2;
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM vouchers", Integer.class)).isEqualTo(expectedVouchers);
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT voucher_no) FROM vouchers", Integer.class))
                .isEqualTo(expectedVouchers);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM entries", Integer.class))
                .isEqualTo(expectedVouchers * 2 + threeLineVouchers);

        TrialBalanceResponse trial = restTemplate.getForObject(
                "/api/trial-balance?asOf=2026-12-31", TrialBalanceResponse.class);
        assertThat(trial.balanced()).isTrue();
        assertThat(trial.debitGrandTotal()).isEqualTo(trial.creditGrandTotal()).isPositive();
    }

    // THREADS 개가 모두 준비된 뒤 한꺼번에 출발한다
    private List<HttpStatusCode> runConcurrently(IntFunction<HttpStatusCode> request) throws Exception {
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<HttpStatusCode>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int n = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return request.apply(n);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<HttpStatusCode> statuses = new ArrayList<>();
            for (Future<HttpStatusCode> f : futures) {
                statuses.add(f.get(60, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    // 스레드 from, from+step, ... 이 보낸 금액(1,000 + 번호)의 합
    private static long sum(int from, int step) {
        long total = 0;
        for (int i = from; i < THREADS; i += step) {
            total += 1_000L + i;
        }
        return total;
    }

    private long balance(long accountId) {
        return restTemplate.getForObject(
                "/api/accounts/" + accountId + "/balance?asOf=2026-12-31", BalanceResponse.class).balance();
    }

    private static String voucher(String debitCode, String creditCode, long amount) {
        return """
                {"voucherDate":"2026-12-28","entries":[
                  {"accountCode":"%s","side":"DEBIT","amount":%d},
                  {"accountCode":"%s","side":"CREDIT","amount":%d}]}
                """.formatted(debitCode, amount, creditCode, amount);
    }

    // 두 계좌에서 amount 씩 빼는 전표
    private static String splitWithdrawal(String firstCode, String secondCode, long amount) {
        return """
                {"voucherDate":"2026-12-28","entries":[
                  {"accountCode":"%s","side":"CREDIT","amount":%d},
                  {"accountCode":"%s","side":"CREDIT","amount":%d},
                  {"accountCode":"3001","side":"DEBIT","amount":%d}]}
                """.formatted(firstCode, amount, secondCode, amount, 2 * amount);
    }

    private static String transfer(String from, String to, long amount) {
        return """
                {"transferDate":"2026-12-28","fromAccountCode":"%s","toAccountCode":"%s","amount":%d}
                """.formatted(from, to, amount);
    }

    private HttpStatusCode post(String path, String body) {
        return post(path, body, null);
    }

    private HttpStatusCode post(String path, String body, String idempotencyKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", "test-user");
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class)
                .getStatusCode();
    }
}
