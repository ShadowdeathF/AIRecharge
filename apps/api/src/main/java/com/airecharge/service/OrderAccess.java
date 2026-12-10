package com.airecharge.service;

import com.airecharge.constant.ErrorCode;
import com.airecharge.context.RequestContext;
import com.airecharge.entity.Order;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.OrderRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@RequiredArgsConstructor
public class OrderAccess {
    private final OrderRepository orders;
    private final HttpServletRequest request;
    private final GuestReceiptService receipts;

    public void require(UUID id) {
        Order order = orders.findById(id).orElseThrow(this::missing);
        if (!owned(order, true)) throw missing();
    }

    public boolean canRedeem(Order order) {
        // Legacy guest lookups by order number alone must never authorize redemption.
        if (order.getUserId() == null && request.getHeader("X-Order-Receipt") == null
                && (order.getSessionToken() == null || order.getSessionToken().isBlank())) return false;
        return owned(order, true);
    }

    public Map<String,Object> scopedQuery(Map<String,Object> body) {
        requireSingleReceipt(body);
        Set<UUID> visible = new LinkedHashSet<>();
        for (String value : values(body, "order_ids")) {
            UUID id = orderId(value);
            orders.findById(id).filter(o -> owned(o, true)).ifPresent(o -> visible.add(o.getId()));
        }
        List<String> emails = values(body, "emails");
        if (!emails.isEmpty()) {
            orders.findByEmailInOrderByCreatedAtDesc(emails).stream().filter(o -> owned(o, false))
                    .forEach(o -> visible.add(o.getId()));
        }
        if (visible.isEmpty()) throw missing();
        return Map.of("order_ids", visible.stream().map(UUID::toString).toList());
    }

    public void requireBatch(Map<String,Object> body) {
        requireSingleReceipt(body);
        for (String id : values(body, "order_ids")) require(orderId(id));
    }

    private void requireSingleReceipt(Map<String,Object> body) {
        if (request.getHeader("X-Order-Receipt")!=null &&
                (values(body,"order_ids").size()!=1 || !values(body,"emails").isEmpty())) throw missing();
    }

    private List<String> values(Map<String,Object> body, String key) {
        Object value = body.get(key);
        if (value == null) return List.of();
        if (!(value instanceof List<?> list) || list.size() > 100 || list.stream().anyMatch(v -> !(v instanceof String))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "查询条件无效");
        }
        return list.stream().map(String.class::cast).toList();
    }

    private UUID orderId(String raw) {
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException invalid) { throw missing(); }
    }

    private boolean owned(Order order, boolean exactId) {
        String receipt=request.getHeader("X-Order-Receipt");
        if(receipt!=null) return exactId && receipts.matches(order,receipt);
        if (order.getUserId() != null) return order.getUserId().equals(RequestContext.getUserId());
        // Historical guest purchases without a session retain their exact-order-number receipt.
        String token = order.getSessionToken();
        if (token == null || token.isBlank()) return exactId;
        return token.equals(request.getHeader("X-Session-Token"));
    }

    private BusinessException missing() {
        return new BusinessException(ErrorCode.ORDER_NOT_FOUND, "未找到属于当前账户或访客会话的订单");
    }
}
