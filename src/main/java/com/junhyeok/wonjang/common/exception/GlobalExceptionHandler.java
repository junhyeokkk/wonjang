package com.junhyeok.wonjang.common.exception;

import com.fasterxml.jackson.databind.JsonMappingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

// @RestControllerAdvice: 모든 @RestController의 예외를 한 곳에서 처리
// NestJS의 ExceptionFilter와 같은 역할
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // DomainException 처리
    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ErrorResponse> handle(DomainException e){
        return ResponseEntity
                .status(e.getStatus())
                .body(ErrorResponse.of(e));
    }
    // @Valid 검증 실패 처리
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handle(MethodArgumentNotValidException e){
        return ResponseEntity
                .status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(ErrorResponse.of("VALIDATION_ERROR", e.getMessage(), e.getBindingResult().getFieldError()));
    }

    // JSON 파싱 실패. 400 INVALID_JSON.
    // 단, amount 에 소수처럼 long 으로 못 읽는 값이 오면 422 INVALID_AMOUNT (ADR-005).
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handle(HttpMessageNotReadableException e){
        if (e.getCause() instanceof JsonMappingException cause && isAmountField(cause)) {
            return ResponseEntity
                    .status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(ErrorResponse.of("INVALID_AMOUNT", "금액은 원 단위 양의 정수여야 합니다",
                            cause.getOriginalMessage()));
        }
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("INVALID_JSON", "요청 본문을 파싱할 수 없습니다",
                        e.getMostSpecificCause().getMessage()));
    }

    private static boolean isAmountField(JsonMappingException e) {
        List<JsonMappingException.Reference> path = e.getPath();
        return !path.isEmpty() && "amount".equals(path.get(path.size() - 1).getFieldName());
    }

    // 필수 헤더 누락 (주로 쓰기 API 의 X-User-Id). 400 MISSING_HEADER. detail 은 e.getHeaderName().
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ErrorResponse> handle(MissingRequestHeaderException e){
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("MISSING_HEADER",
                        "필수 헤더가 누락되었습니다: " + e.getHeaderName(), e.getHeaderName()));
    }

    // 경로/쿼리 파라미터 타입 변환 실패 (예: GET /accounts/abc 에서 Long 변환 실패).
    // 400 INVALID_PARAMETER. detail 은 e.getName().
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handle(MethodArgumentTypeMismatchException e){
        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("INVALID_PARAMETER",
                        "파라미터 타입이 잘못되었습니다: " + e.getName(), e.getName()));
    }

    // 안전망. 위에서 안 잡힌 모든 예외는 500. 내부 메시지 노출 금지 — 로그로만.
    // 없는 URL(404)·지원 안 하는 메서드(405)처럼 Spring 이 상태 코드를 아는 예외는 그 코드를 유지한다.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handle(Exception e){
        if (e instanceof org.springframework.web.ErrorResponse springError
                && springError.getStatusCode() instanceof HttpStatus status
                && status.is4xxClientError()) {
            return ResponseEntity
                    .status(status)
                    .headers(springError.getHeaders())
                    .body(ErrorResponse.of(status.name(), status.getReasonPhrase()));
        }
        log.error("unhandled exception", e);
        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("INTERNAL_ERROR", "서버 오류"));
    }

}
