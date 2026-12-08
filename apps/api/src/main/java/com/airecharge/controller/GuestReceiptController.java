package com.airecharge.controller;

import com.airecharge.common.ApiResponse;
import com.airecharge.service.GuestReceiptService;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class GuestReceiptController {
    private final GuestReceiptService receipts;

    public record Recovery(String email) {}

    @PostMapping("/orders/{id}/receipt-email")
    public ApiResponse<?> recover(@PathVariable UUID id, @RequestBody Recovery request) {
        receipts.requestEmail(id, request.email());
        return ApiResponse.success();
    }
}
