package com.airecharge.service.impl;

import com.airecharge.common.PageResult;
import com.airecharge.constant.ErrorCode;
import com.airecharge.constant.OrderStatus;
import com.airecharge.entity.Order;
import com.airecharge.entity.User;
import com.airecharge.exception.BusinessException;
import com.airecharge.model.request.ChangePasswordRequest;
import com.airecharge.model.response.UserProfileResponse;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final PasswordEncoder passwordEncoder;

    @Override
    public UserProfileResponse getProfile(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "用户不存在"));
        return UserProfileResponse.from(user);
    }

    @Override
    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "用户不存在"));
        if (!passwordEncoder.matches(request.getOldPassword(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.OLD_PASSWORD_WRONG, "原密码错误");
        }
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
    }

    @Override
    @Transactional
    public PageResult<?> getOrders(UUID userId, String status, int page, int pageSize) {
        PageRequest pageable = PageRequest.of(page - 1, pageSize);
        Page<Order> orderPage;
        var taskFilters = Map.of("WAIT_AUTHORIZATION",java.util.List.of("WAIT_AUTHORIZATION"),
                "IN_PROGRESS",java.util.List.of("CHECKING","QUEUED","PROCESSING","VERIFYING","ENTITLEMENT_PENDING"),
                "EXCEPTION",java.util.List.of("FAILED","MANUAL_REVIEW"));
        if (status != null && taskFilters.containsKey(status)) {
            orderPage = orderRepository.findMyFulfillmentOrders(userId,taskFilters.get(status),pageable);
        } else if (status != null) {
            OrderStatus os;
            try {
                os = OrderStatus.valueOf(status);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "无效的订单状态: " + status);
            }
            orderPage = orderRepository.findByUserIdAndStatusOrderByCreatedAtDesc(
                    userId, os, pageable);
        } else {
            orderPage = orderRepository.findByUserIdOrderByCreatedAtDesc(userId, pageable);
        }

        var list = orderPage.getContent().stream().map(this::toOrderBrief).toList();
        return PageResult.of(orderPage, list);
    }



    private Map<String, Object> toOrderBrief(Order o) {
        Map<String, Object> map = new HashMap<>();
        map.put("id", o.getId());
        map.put("total_amount", o.getTotalAmount());
        map.put("actual_amount", o.getActualAmount());
        map.put("status", o.getStatus().name());
        map.put("payment_state",o.paymentState());
        map.put("order_type", o.getOrderType().name());
        map.put("payment_method", o.getPaymentMethod());
        map.put("created_at", o.getCreatedAt());
        return map;
    }
}
