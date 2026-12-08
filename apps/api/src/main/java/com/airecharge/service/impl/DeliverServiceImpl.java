package com.airecharge.service.impl;

import com.airecharge.constant.CardKeyStatus;
import com.airecharge.constant.ErrorCode;
import com.airecharge.constant.OrderStatus;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.airecharge.service.DeliverService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class DeliverServiceImpl implements DeliverService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final CardKeyRepository cardKeyRepository;
    private final com.airecharge.recharge.NotificationService notices;
    private final com.airecharge.recharge.RechargeWorkflow recharge;
    private final com.airecharge.recharge.RechargeTasks tasks;
    private final org.springframework.context.ApplicationEventPublisher financeEvents;

    @Override
    @SuppressWarnings("unchecked")
    @Transactional
    public List<?> queryOrders(Map<String, Object> request) {
        Set<UUID> orderIds = new LinkedHashSet<>();

        List<String> orderIdStrs = (List<String>) request.get("order_ids");
        if (orderIdStrs != null) {
            orderIdStrs.forEach(id -> orderIds.add(UUID.fromString(id)));
        }

        List<String> emails = (List<String>) request.get("emails");
        if (emails != null && !emails.isEmpty()) {
            List<Order> emailOrders = orderRepository.findByEmailInOrderByCreatedAtDesc(emails);
            emailOrders.forEach(o -> orderIds.add(o.getId()));
        }

        if (orderIds.isEmpty()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在");
        }

        List<Order> orders = orderRepository.findByIdIn(new ArrayList<>(orderIds));


        // Sort by createdAt desc
        orders.sort((a, b) -> b.getCreatedAt().compareTo(a.getCreatedAt()));

        Set<UUID> taskOrders = tasks.ordersWithTasks(orderIds);
        return orders.stream().map(o -> {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", o.getId());
            map.put("total_amount", o.getTotalAmount());
            map.put("actual_amount", o.getActualAmount());
            map.put("status", o.getStatus().name());
            map.put("has_recharge_tasks", taskOrders.contains(o.getId()));
            map.put("order_type", o.getOrderType().name());
            map.put("payment_method", o.getPaymentMethod());
            map.put("created_at", o.getCreatedAt());
            return map;
        }).toList();
    }

    @Override
    @SuppressWarnings("unchecked")
    @Transactional
    public List<?> deliverOrders(Map<String, Object> request) {
        List<String> orderIdStrs = (List<String>) request.get("order_ids");
        if (orderIdStrs == null || orderIdStrs.isEmpty()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在");
        }

        List<Map<String, Object>> results = new ArrayList<>();
        for (String idStr : orderIdStrs) {
            UUID orderId = UUID.fromString(idStr);
            results.add(deliverSingleOrder(orderId));
        }
        return results;
    }

    private Map<String, Object> deliverSingleOrder(UUID orderId) {
        // F2: 悲观锁 — 防止同一 PAID 订单被并发请求重复发货分配双份卡密
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("order_id", orderId);

        if ("WALLET_RECHARGE".equals(order.getOrderType().name())) throw com.airecharge.recharge.FulfillmentCatalog.bad("充值订单没有商品交付");
        switch (order.getStatus()) {
            case DELIVERED -> {
                result.put("status", "DELIVERED");
                result.put("groups", buildCardKeyGroups(orderId));
            }
            case PAID -> {
                List<OrderItem> items = orderItemRepository.findByOrderId(orderId);
                // F17: 发货前校验所有订单项数量，异常时立即标记 EXPIRED，防止前端反复重试
                for (OrderItem item : items) {
                    if (item.getQuantity() <= 0) {
                        log.error("Order {} contains item with invalid quantity={}, marking EXPIRED to block retries",
                                orderId, item.getQuantity());
                        order.setStatus(OrderStatus.EXPIRED);
                        orderRepository.save(order);
                        result.put("status", "EXPIRED");
                        result.put("groups", List.of());
                        return result;
                    }
                }
                order.setFulfillmentCheckAt(LocalDateTime.now().plusSeconds(30));
                if (items.isEmpty() || !recharge.prepare(order,items)) {
                    result.put("status", "PAID");
                    result.put("groups", List.of());
                    return result;
                }
                try {
                    Map<OrderItem, List<CardKey>> planned = new LinkedHashMap<>();
                    Set<UUID> selectedKeys = new HashSet<>();
                    Map<String, Integer> selectedPerSku = new HashMap<>();
                    List<OrderItem> allocationItems = items.stream().filter(OrderItem::usesCdkDelivery).sorted(Comparator.comparing(
                            (OrderItem item) -> item.getProductId().toString() + ":" + String.valueOf(item.getSpecId()))
                            .thenComparing(item -> item.getId().toString())).toList();
                    for (OrderItem item : allocationItems) {
                        String sku = item.getProductId() + ":" + String.valueOf(item.getSpecId());
                        int already = selectedPerSku.getOrDefault(sku, 0);
                        List<CardKey> keys = cardKeyRepository.findAndLockAvailable(
                                item.getProductId(), item.getSpecId(), item.getQuantity() + already)
                                .stream().filter(key -> !selectedKeys.contains(key.getId())).limit(item.getQuantity()).toList();
                        if (keys.size() < item.getQuantity()) {
                            throw new BusinessException(ErrorCode.ORDER_OUT_OF_STOCK, "缺货补货中，请联系客服");
                        }
                        keys.forEach(key -> selectedKeys.add(key.getId()));
                        selectedPerSku.put(sku, already + keys.size());
                        planned.put(item, keys);
                    }
                    // Validate and lock the entire order before changing stock or triggering cost attribution.
                    for (var allocation : planned.entrySet()) {
                        OrderItem item = allocation.getKey();
                        for (CardKey key : allocation.getValue()) {
                            key.setStatus(CardKeyStatus.SOLD);
                            key.setOrderId(orderId);
                            key.setOrderItemId(item.getId());
                            key.setSoldAt(LocalDateTime.now());
                            cardKeyRepository.save(key);
                        }
                    }

                    order.setStatus(OrderStatus.DELIVERED);
                    order.setDeliveredAt(LocalDateTime.now());
                    orderRepository.save(order);
                    financeEvents.publishEvent(new com.airecharge.finance.FinanceOrderEvent(orderId));


                    if (!planned.isEmpty()) notices.delivery(orderId,order.getEmail());

                    result.put("status", "DELIVERED");
                    result.put("groups", buildCardKeyGroups(orderId));
                } catch (BusinessException e) {
                    result.put("status", "PAID");
                    result.put("groups", List.of());
                    log.warn("Deliver failed for order {}: {}", orderId, e.getMessage());
                }
            }
            case PENDING -> {
                result.put("status", "PENDING");
                result.put("groups", List.of());
            }
            case EXPIRED -> {
                result.put("status", "EXPIRED");
                result.put("groups", List.of());
            }
        }
        result.putIfAbsent("status",order.getStatus().name());
        result.putIfAbsent("groups",List.of());
        return result;
    }

    @Override
    public String exportCardKeys(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND, "订单不存在"));
        if ("WALLET_RECHARGE".equals(order.getOrderType().name()) || order.getStatus() != OrderStatus.DELIVERED) {
            throw new BusinessException(ErrorCode.ORDER_NOT_PAID, "订单未发货");
        }

        List<CardKey> keys = cardKeyRepository.deliveredCustomerKeys(orderId);
        List<OrderItem> items = orderItemRepository.findByOrderId(orderId);
        Map<UUID, OrderItem> itemMap = items.stream().collect(Collectors.toMap(OrderItem::getId, i -> i));

        StringBuilder sb = new StringBuilder();
        sb.append("订单号: ").append(orderId).append("\n");
        sb.append("=".repeat(40)).append("\n\n");

        Map<UUID, List<CardKey>> grouped = keys.stream()
                .filter(k -> k.getOrderItemId() != null)
                .collect(Collectors.groupingBy(CardKey::getOrderItemId));

        for (Map.Entry<UUID, List<CardKey>> entry : grouped.entrySet()) {
            OrderItem item = itemMap.get(entry.getKey());
            if (item != null) {
                sb.append("商品: ").append(item.getProductTitle());
                if (item.getSpecName() != null) sb.append(" [").append(item.getSpecName()).append("]");
                sb.append("\n");
                for (CardKey key : entry.getValue()) {
                    sb.append(key.getContent()).append("\n");
                }
                sb.append("\n");
            }
        }
        return sb.toString();
    }

    private List<Map<String, Object>> buildCardKeyGroups(UUID orderId) {
        List<CardKey> keys = cardKeyRepository.deliveredCustomerKeys(orderId);
        List<OrderItem> items = orderItemRepository.findByOrderId(orderId);
        Map<UUID, OrderItem> itemMap = items.stream().collect(Collectors.toMap(OrderItem::getId, i -> i));

        Map<UUID, List<CardKey>> grouped = keys.stream()
                .filter(k -> k.getOrderItemId() != null)
                .collect(Collectors.groupingBy(CardKey::getOrderItemId));

        List<Map<String, Object>> groups = new ArrayList<>();
        for (Map.Entry<UUID, List<CardKey>> entry : grouped.entrySet()) {
            OrderItem item = itemMap.get(entry.getKey());
            if (item != null) {
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("product_title", item.getProductTitle());
                g.put("spec_name", item.getSpecName());
                g.put("card_keys", entry.getValue().stream().map(CardKey::getContent).toList());
                groups.add(g);
            }
        }
        return groups;
    }

}
