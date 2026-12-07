package com.airecharge.controller;

import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;
import com.airecharge.service.MockPaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class MockPaymentController {
    private final MockPaymentService mockPayments;

    @PostMapping("/{id}/mock-pay")
    public ApiResponse<?> complete(@PathVariable UUID id,
            @RequestHeader(value = "X-Session-Token", required = false) String sessionToken) {
        return ApiResponse.success(mockPayments.complete(id, RequestContext.getUserId(), sessionToken));
    }
}
