package com.junhyeok.wonjang.account;

import com.junhyeok.wonjang.AC;
import com.junhyeok.wonjang.account.domain.Account;
import com.junhyeok.wonjang.account.domain.AccountRepository;
import com.junhyeok.wonjang.account.domain.AccountType;
import com.junhyeok.wonjang.account.application.AccountResponse;
import com.junhyeok.wonjang.account.application.CreateAccountRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;

import java.time.OffsetDateTime;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.PATCH;

// @SpringBootTest: 전체 Spring 컨텍스트 로드 (실제 서버 기동)
// RANDOM_PORT: 랜덤 포트로 Tomcat 기동 → 포트 충돌 방지
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")  // application-test.yml 활성화 → Testcontainers PostgreSQL
class AccountApiTest {

    @Autowired
    private TestRestTemplate restTemplate;  // 테스트용 HTTP 클라이언트

    @Autowired
    private AccountRepository accountRepository;

    @BeforeEach
    void setUp() {
        accountRepository.deleteAll();  // 테스트 간 격리
    }

    @Test
    @DisplayName(AC.AC_01)
    void ac01_validAccount_createdWith201() {

        CreateAccountRequest request = new CreateAccountRequest("1101", "현금", AccountType.ASSET);

        ResponseEntity<AccountResponse> response =
                restTemplate.postForEntity("/api/accounts", withUser(request), AccountResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().code()).isEqualTo("1101");
    }

    @Test
    @DisplayName(AC.AC_02)
    void ac02_duplicateCode_rejectedWith409() {

        // 같은 코드 선점 → 중복 상황 만들기
        accountRepository.save(new Account("1101", "현금", AccountType.ASSET, "test-user"));

        CreateAccountRequest request = new CreateAccountRequest("1101", "현금", AccountType.ASSET);
        ResponseEntity<Void> response =
                restTemplate.postForEntity("/api/accounts", withUser(request), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName(AC.AC_03)
    void ac03_deactivate_setsActiveFalse() {

        Account saved = accountRepository.save(new Account("1101", "현금", AccountType.ASSET, "test-user"));

        ResponseEntity<AccountResponse> response = restTemplate.exchange(
                "/api/accounts/{id}/deactivate",
                PATCH,
                withUser(null),
                AccountResponse.class,
                saved.getId()
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().active()).isFalse();
    }

    // @Valid 검증 — AC 번호 없음 (공통 입력 검증)
    @Test
    @DisplayName("validation_blankCode_rejectedWith422")
    void validation_blankCode_rejectedWith422() {

        CreateAccountRequest request = new CreateAccountRequest("", "현금", AccountType.ASSET);

        ResponseEntity<Void> response =
                restTemplate.postForEntity("/api/accounts", withUser(request), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
    }

    @Test
    @DisplayName(AC.AC_26 + " — 계정 등록")
    void ac26_createAccount_recordsUserAndTime() {
        CreateAccountRequest request = new CreateAccountRequest("1101", "현금", AccountType.ASSET);

        restTemplate.postForEntity("/api/accounts", withUser(request), AccountResponse.class);

        Account saved = accountRepository.findByCode("1101").orElseThrow();
        assertThat(saved.getCreatedBy()).isEqualTo("test-user");
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getDeactivatedBy()).isNull();
    }

    @Test
    @DisplayName(AC.AC_26 + " — 계정 비활성화. 다시 비활성화해도 첫 기록 유지")
    void ac26_deactivateAccount_recordsFirstUserAndTime() {
        Long id = accountRepository.save(new Account("1101", "현금", AccountType.ASSET, "creator")).getId();

        deactivateAs(id, "first-user");
        Account first = accountRepository.findById(id).orElseThrow();
        OffsetDateTime firstAt = first.getDeactivatedAt();
        assertThat(first.getCreatedBy()).isEqualTo("creator");
        assertThat(first.getDeactivatedBy()).isEqualTo("first-user");
        assertThat(firstAt).isNotNull();

        assertThat(deactivateAs(id, "second-user").getStatusCode()).isEqualTo(HttpStatus.OK);
        Account second = accountRepository.findById(id).orElseThrow();
        assertThat(second.getDeactivatedBy()).isEqualTo("first-user");
        assertThat(second.getDeactivatedAt()).isEqualTo(firstAt);
    }

    @Test
    @DisplayName(AC.AC_26 + " — 헤더 없으면 400, 아무것도 안 바뀜")
    void ac26_missingUserId_rejectedWith400() {
        Long id = accountRepository.save(new Account("1101", "현금", AccountType.ASSET, "test-user")).getId();

        ResponseEntity<String> create = restTemplate.postForEntity("/api/accounts",
                new CreateAccountRequest("1102", "예금", AccountType.ASSET), String.class);
        ResponseEntity<String> deactivate = restTemplate.exchange(
                "/api/accounts/{id}/deactivate", PATCH, null, String.class, id);

        assertThat(create.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(create.getBody()).contains("MISSING_HEADER");
        assertThat(deactivate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(deactivate.getBody()).contains("MISSING_HEADER");
        assertThat(accountRepository.existsByCode("1102")).isFalse();
        assertThat(accountRepository.findById(id).orElseThrow().isActive()).isTrue();
    }

    private ResponseEntity<AccountResponse> deactivateAs(Long id, String userId) {
        return restTemplate.exchange("/api/accounts/{id}/deactivate", PATCH,
                withUser(null, userId), AccountResponse.class, id);
    }

    private static HttpEntity<Object> withUser(Object body) {
        return withUser(body, "test-user");
    }

    private static HttpEntity<Object> withUser(Object body, String userId) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-User-Id", userId);
        return new HttpEntity<>(body, headers);
    }
}
