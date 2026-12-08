package com.airecharge.controller;

import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;
import com.airecharge.service.DeliverService;
import com.airecharge.service.OrderService;
import com.airecharge.service.MockPaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class OrderController {

    private final com.airecharge.service.OrderAccess access;
    private final com.airecharge.service.impl.WebhookServiceImpl confirmations;
    private final OrderService orderService;
    private final DeliverService deliverService;
    private final com.airecharge.service.PaymentService paymentService;

    @PostMapping
    public ApiResponse<?> createOrder(@RequestBody Map<String, Object> request,
                                      @RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
                                      HttpServletRequest httpRequest, HttpServletResponse response) {
        if (RequestContext.getUserId() == null && (sessionToken == null || sessionToken.isBlank())) {
            sessionToken = UUID.randomUUID().toString();
            response.setHeader("X-Session-Token", sessionToken);
        }
        return ApiResponse.success(orderService.createDirectOrder(
                request, RequestContext.getUserId(), httpRequest.getRemoteAddr(), sessionToken));
    }

    @PostMapping("/from-cart")
    public ApiResponse<?> createCartOrder(@RequestBody Map<String, Object> request,
                                          @RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
                                          HttpServletRequest httpRequest) {
        return ApiResponse.success(orderService.createCartOrder(
                request, RequestContext.getUserId(), httpRequest.getRemoteAddr(), sessionToken));
    }

    @PostMapping("/checkout-receipt")
    public ApiResponse<?> checkoutReceipt(@RequestBody Map<String,String> request,
            @RequestHeader(value="X-Session-Token",required=false) String sessionToken) {
        UUID id=orderService.findCheckoutReceipt(request.get("idempotency_key"),request.get("order_type"),
                request.get("payment_method"),RequestContext.getUserId(),sessionToken);
        return ApiResponse.success(Map.of("order_id",id));
    }

    @GetMapping("/{id}/status")
    public ApiResponse<?> getOrderStatus(@PathVariable UUID id) {
        access.require(id);
        return ApiResponse.success(orderService.getOrderStatus(id));
    }

    @PostMapping("/{id}/refresh")
    public ApiResponse<?> refreshOrderStatus(@PathVariable UUID id) {
        access.require(id);
        confirmations.refresh(id);
        return ApiResponse.success(orderService.getOrderStatus(id));
    }

    @PostMapping("/query")
    public ApiResponse<?> queryOrders(@RequestBody Map<String, Object> request) {
        return ApiResponse.success(deliverService.queryOrders(access.scopedQuery(request)));
    }

    @PostMapping("/deliver")
    public ApiResponse<?> deliverOrders(@RequestBody Map<String, Object> request) {
        access.requireBatch(request);
        return ApiResponse.success(deliverService.deliverOrders(request));
    }

    @GetMapping("/{id}/export")
    public void exportCardKeys(@PathVariable UUID id, HttpServletResponse response) throws Exception {
        access.require(id);
        String content = deliverService.exportCardKeys(id);
        response.setContentType("text/plain; charset=UTF-8");
        response.setHeader("Content-Disposition", "attachment; filename=card-keys-" + id + ".txt");
        response.getWriter().write(content);
    }

    /**
     * 重新发起支付（移动端支付取消/失败后重试）
     */
    @PostMapping("/{id}/repay")
    public ApiResponse<?> repayOrder(@PathVariable UUID id,
                                     @RequestBody(required = false) Map<String, String> body) {
        access.require(id);
        confirmations.refresh(id);
        String device = body != null ? body.get("device") : null;
        return ApiResponse.success(paymentService.repay(id, device, RequestContext.getUserId()));
    }

}
