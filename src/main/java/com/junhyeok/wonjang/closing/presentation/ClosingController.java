package com.junhyeok.wonjang.closing.presentation;

import com.junhyeok.wonjang.closing.application.ClosingResponse;
import com.junhyeok.wonjang.closing.application.ClosingService;
import com.junhyeok.wonjang.closing.application.CreateClosingRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/closings")
public class ClosingController {

    private final ClosingService closingService;

    public ClosingController(ClosingService closingService) {
        this.closingService = closingService;
    }

    // F6 일마감. 되돌리는 API 는 없다.
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ClosingResponse close(
            @RequestHeader("X-User-Id") String userId,
            @RequestBody @Valid CreateClosingRequest request) {
        return closingService.close(request, userId);
    }
}
