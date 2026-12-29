package com.junhyeok.wonjang.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.junhyeok.wonjang.AC;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;

// AC-25: 도메인 예외가 아닌 에러(파싱·헤더·파라미터·라우팅·미처리 예외)도
// 올바른 상태 코드와 {code, message, detail} 로 나가는지 확인한다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(ErrorResponseApiTest.BoomController.class)
class ErrorResponseApiTest {

    private static final String VALID_VOUCHER = """
            {"voucherDate":"2026-10-23","entries":[
              {"accountCode":"1101","side":"DEBIT","amount":1000},
              {"accountCode":"4001","side":"CREDIT","amount":1000}]}
            """;

    @Autowired private TestRestTemplate restTemplate;

    @Test
    @DisplayName(AC.AC_25 + " — 깨진 JSON 은 400")
    void ac25_malformedJson_rejectedWith400() {
        assertError(exchange(HttpMethod.POST, "/api/vouchers", "{bad", true),
                HttpStatus.BAD_REQUEST, "INVALID_JSON");
    }

    @Test
    @DisplayName(AC.AC_25 + " — X-User-Id 누락은 400")
    void ac25_missingUserIdHeader_rejectedWith400() {
        ResponseEntity<JsonNode> res = exchange(HttpMethod.POST, "/api/vouchers", VALID_VOUCHER, false);

        assertError(res, HttpStatus.BAD_REQUEST, "MISSING_HEADER");
        assertThat(res.getBody().get("detail").asText()).isEqualTo("X-User-Id");
    }

    @Test
    @DisplayName(AC.AC_25 + " — 파라미터 타입 오류는 400")
    void ac25_invalidPathVariable_rejectedWith400() {
        assertError(exchange(HttpMethod.GET, "/api/accounts/abc/balance", null, true),
                HttpStatus.BAD_REQUEST, "INVALID_PARAMETER");
    }

    @Test
    @DisplayName(AC.AC_25 + " — 없는 URL 은 404")
    void ac25_unknownUrl_respondsWith404() {
        assertError(exchange(HttpMethod.GET, "/api/nope", null, true),
                HttpStatus.NOT_FOUND, "NOT_FOUND");
    }

    @Test
    @DisplayName(AC.AC_25 + " — 지원하지 않는 메서드는 405")
    void ac25_unsupportedMethod_respondsWith405() {
        assertError(exchange(HttpMethod.PUT, "/api/vouchers", VALID_VOUCHER, true),
                HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED");
    }

    @Test
    @DisplayName(AC.AC_25 + " — 미처리 예외는 500, 내부 메시지는 숨김")
    void ac25_unhandledException_respondsWith500_withoutInternalMessage() {
        ResponseEntity<JsonNode> res = exchange(HttpMethod.GET, "/test/boom", null, true);

        assertError(res, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
        assertThat(res.getBody().toString()).doesNotContain("secret");
    }

    private ResponseEntity<JsonNode> exchange(HttpMethod method, String url, String body, boolean withUser) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (withUser) headers.set("X-User-Id", "test-user");
        return restTemplate.exchange(url, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private void assertError(ResponseEntity<JsonNode> res, HttpStatus status, String code) {
        assertThat(res.getStatusCode()).isEqualTo(status);
        assertThat(res.getBody()).isNotNull();
        assertThat(res.getBody().fieldNames()).toIterable()
                .containsExactlyInAnyOrder("code", "message", "detail");
        assertThat(res.getBody().get("code").asText()).isEqualTo(code);
    }

    @TestConfiguration
    @RestController
    static class BoomController {
        @GetMapping("/test/boom")
        String boom() {
            throw new IllegalStateException("secret");
        }
    }
}
