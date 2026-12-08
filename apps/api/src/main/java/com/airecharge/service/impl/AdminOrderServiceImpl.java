package com.airecharge.service.impl;

import com.airecharge.common.PageResult;
import com.airecharge.constant.ErrorCode;
import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.Order;
import com.airecharge.entity.OrderItem;
import com.airecharge.entity.User;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.OrderItemRepository;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.service.AdminOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class AdminOrderServiceImpl implements AdminOrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final UserRepository userRepository;
    private final WebhookServiceImpl confirmations;
    private final com.airecharge.wallet.PaidOrderService paid;

    @Override
    public PageResult<?> listOrders(String status, String orderType, String paymentMethod,
                                     Boolean isRiskFlagged, String keyword, int page, int pageSize) {
        var pageable = PageRequest.of(page - 1, pageSize);
        OrderStatus os = null;
        OrderType ot = null;
        try {
            if (status != null) os = OrderStatus.valueOf(status);
            if (orderType != null) ot = OrderType.valueOf(orderType);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "无效的筛选参数: " + e.getMessage());
        }
        Page<Order> orderPage;
        if (keyword != null && !keyword.isBlank()) {
            orderPage = orderRepository.findAdminOrdersByKeyword(os, ot, paymentMethod, isRiskFlagged, "%" + keyword + "%", pageable);
        } else {
            orderPage = orderRepository.findAdminOrders(os, ot, paymentMethod, isRiskFlagged, pageable);
        }

        var list = orderPage.getContent().stream().map(this::toAdminOrder).toList();
        return PageResult.of(orderPage, list);
    }

    @Override
    public Object getOrderDetail(UUID id) {
        Order order = orderRepository.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));
        return toAdminOrder(order);
    }

    @Override
    @Transactional
    public void markPaid(UUID id) {
        Order order = orderRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));
        if ("wallet".equals(order.getPaymentMethod()) || "WALLET_RECHARGE".equals(order.getOrderType().name())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "该订单必须通过账户扣款或支付平台核验");
        }
        if ("alipay".equals(order.getPaymentMethod()) || "wechat".equals(order.getPaymentMethod())) {
            confirmations.refresh(id);
            if (order.getPaidAt() == null) throw new BusinessException(ErrorCode.BAD_REQUEST, "网关尚未核实到账，请核对平台账单");
            return;
        }
        if ("mock".equals(order.getPaymentMethod())) throw new BusinessException(ErrorCode.BAD_REQUEST,"请使用测试支付入口");
        if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.EXPIRED) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "仅 PENDING 或 EXPIRED 状态订单可标记为已支付");
        }
        if (order.getStatus() == OrderStatus.EXPIRED) order.setStatus(OrderStatus.PENDING);
        paid.confirmLocked(order);
    }

    private Map<String, Object> toAdminOrder(Order o) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", o.getId());
        map.put("total_amount", o.getTotalAmount());
        map.put("actual_amount", o.getActualAmount());
        map.put("status", o.getStatus().name());
        map.put("payment_state",o.paymentState());
        map.put("order_type", o.getOrderType().name());
        map.put("payment_method", o.getPaymentMethod());
        map.put("created_at", o.getCreatedAt());
        map.put("email", o.getEmail());
        map.put("expires_at", o.getExpiresAt());
        map.put("paid_at", o.getPaidAt());
        map.put("delivered_at", o.getDeliveredAt());
        map.put("user_id", o.getUserId());
        map.put("is_risk_flagged", o.isRiskFlagged());

        if (o.getUserId() != null) {
            userRepository.findById(o.getUserId()).ifPresent(u -> map.put("username", u.getUsername()));
        }

        List<OrderItem> items = orderItemRepository.findByOrderId(o.getId());
        map.put("items", items.stream().map(i -> {
            Map<String, Object> im = new LinkedHashMap<>();
            im.put("id", i.getId());
            im.put("product_id", i.getProductId());
            im.put("product_title", i.getProductTitle());
            im.put("spec_name", i.getSpecName());
            im.put("quantity", i.getQuantity());
            im.put("unit_price", i.getUnitPrice());
            im.put("subtotal", i.getSubtotal());
            return im;
        }).toList());
        return map;
    }
}
