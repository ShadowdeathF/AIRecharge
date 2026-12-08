package com.airecharge.controller;

import com.airecharge.annotation.LogOperation;
import com.airecharge.common.ApiResponse;
import com.airecharge.service.AdminPaymentChannelService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/admin/payment-channels")
@RequiredArgsConstructor
public class AdminPaymentChannelController {

    private final AdminPaymentChannelService adminPaymentChannelService;

    private final com.airecharge.repository.WebhookEventRepository events;

    public record Callback(UUID orderId, String channel, String reference, String result, java.time.LocalDateTime receivedAt) {}

    @GetMapping("/callbacks")
    public ApiResponse<?> callbacks(@RequestParam(defaultValue="1") int page) {
        if (page < 1) throw new com.airecharge.exception.BusinessException(com.airecharge.constant.ErrorCode.BAD_REQUEST,"页码无效");
        var rows = events.findAll(org.springframework.data.domain.PageRequest.of(page-1,50,org.springframework.data.domain.Sort.by("createdAt").descending()));
        return ApiResponse.success(com.airecharge.common.PageResult.of(rows, rows.stream().map(e ->
                new Callback(e.getOrderId(),e.getChannelCode(),e.getEventId(),e.getProcessResult(),e.getCreatedAt())).toList()));
    }

    @GetMapping
    public ApiResponse<?> listChannels() {
        return ApiResponse.success(adminPaymentChannelService.listChannels());
    }

    @LogOperation(action = "payment.create", targetType = "PAYMENT_CHANNEL", detail = "'创建支付渠道'")
    @PostMapping
    public ApiResponse<Void> createChannel(@RequestBody Map<String, Object> request) {
        adminPaymentChannelService.createChannel(request);
        return ApiResponse.success();
    }

    @LogOperation(action = "payment.update", targetType = "PAYMENT_CHANNEL", targetId = "#id", detail = "'修改支付渠道'")
    @PutMapping("/{id}")
    public ApiResponse<Void> updateChannel(@PathVariable UUID id, @RequestBody Map<String, Object> request) {
        adminPaymentChannelService.updateChannel(id, request);
        return ApiResponse.success();
    }

    @LogOperation(action = "payment.delete", targetType = "PAYMENT_CHANNEL", targetId = "#id", detail = "'删除支付渠道'")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteChannel(@PathVariable UUID id) {
        adminPaymentChannelService.deleteChannel(id);
        return ApiResponse.success();
    }
}
