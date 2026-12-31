package com.junhyeok.wonjang.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

// AC-26: 요청자로 남길 수 없는 X-User-Id(빈 값, 50자 초과)는 모든 쓰기 API 가 거부한다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class UserIdHeaderApiTest {

    private static final String ACCOUNT = """
            {"code":"1102","name":"예금","type":"ASSET"}
            """;
    private static final String VOUCHER = """
            {"voucherDate":"2026-10-23","entries":[
              {"accountCode":"1101","side":"DEBIT","amount":1000},
              {"accountCode":"4001","side":"CREDIT","amount":1000}]}
            """;
    private static final String TRANSFER = """
            {"transferDate":"2026-10-23","fromAccountCode":"1101","toAccountCode":"1103","amount":1000}
            """;
    private static final String CLOSING = """
            {"closingDate":"2026-10-23"}
            """;

    @Autowired private TestRestTemplate restTemplate;
    @Autowired private AccountRepository accountRepository;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE entries, vouchers, accounts RESTART IDENTITY CASCADE");
        accountRepository.save(new Account("1101", "국민은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("1103", "신한은행", AccountType.ASSET, "test-user"));
        accountRepository.save(new Account("4001", "매출", AccountType.REVENUE, "test-user"));
        // 역분개·이체가 헤더만 정상이면 성공하도록 전표 하나(id=1)를 넣어 둔다
        assertThat(send("POST", "/api/vouchers", "test-user").getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    // 마감이 남으면 다른 테스트의 전표가 PERIOD_CLOSED 로 거부된다
    @AfterEach
    void reopen() {
        jdbc.execute("TRUNCATE closings");
        jdbc.update("UPDATE ledger_state SET closed_through = NULL");
    }

    @ParameterizedTest(name = "{0} {1}")
    @DisplayName(AC.AC_26 + " — 빈 값과 51자는 400, 50자는 통과")
    @CsvSource({
            "POST,  /api/accounts",
            "PATCH, /api/accounts/1/deactivate",
            "POST,  /api/vouchers",
            "POST,  /api/vouchers/1/reverse",
            "POST,  /api/transfers/internal",
            "POST,  /api/closings"
    })
    void ac26_invalidUserId_rejectedWith400_onEveryWriteApi(String method, String url) {
        assertRejected(send(method, url, ""));
        assertRejected(send(method, url, "   "));
        assertRejected(send(method, url, "u".repeat(51)));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM vouchers", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM accounts WHERE active", Integer.class)).isEqualTo(3);

        assertThat(send(method, url, "u".repeat(50)).getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    @DisplayName("userIdHeader_ignoredOnReadApi")
    void userIdHeader_ignoredOnReadApi() {
        assertThat(send("GET", "/api/accounts", "u".repeat(51)).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void assertRejected(ResponseEntity<JsonNode> res) {
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().get("code").asText()).isEqualTo("INVALID_PARAMETER");
        assertThat(res.getBody().get("detail").asText()).isEqualTo("X-User-Id");
    }

    private ResponseEntity<JsonNode> send(String method, String url, String userId) {
        String body = switch (url) {
            case "/api/accounts" -> method.equals("POST") ? ACCOUNT : null;
            case "/api/vouchers" -> VOUCHER;
            case "/api/transfers/internal" -> TRANSFER;
            case "/api/closings" -> CLOSING;
            default -> null;
        };
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-User-Id", userId);
        return restTemplate.exchange(url, HttpMethod.valueOf(method), new HttpEntity<>(body, headers), JsonNode.class);
    }
}
