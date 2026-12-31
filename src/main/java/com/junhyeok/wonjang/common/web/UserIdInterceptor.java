package com.junhyeok.wonjang.common.web;

import com.junhyeok.wonjang.common.exception.InvalidUserIdException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

// AC-26: 쓰기 API 의 X-User-Id 값 검사. 컨트롤러마다 두지 않고 여기 한 곳에서 막는다.
// 헤더가 아예 없는 경우는 컨트롤러의 @RequestHeader 가 400 MISSING_HEADER 로 거부한다.
public class UserIdInterceptor implements HandlerInterceptor {

    private static final String HEADER = "X-User-Id";
    private static final int MAX_LENGTH = 50;   // vouchers.created_by, accounts.created_by VARCHAR(50)
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod && WRITE_METHODS.contains(request.getMethod())) {
            String userId = request.getHeader(HEADER);
            if (userId != null && (userId.isBlank() || userId.length() > MAX_LENGTH)) {
                throw new InvalidUserIdException(MAX_LENGTH);
            }
        }
        return true;
    }
}
