package com.airecharge.recharge;

import static com.airecharge.recharge.FulfillmentCatalog.bad;

import com.airecharge.common.ApiResponse;
import com.airecharge.constant.OrderStatus;
import com.airecharge.context.RequestContext;
import com.airecharge.entity.CardKey;
import com.airecharge.repository.CardKeyRepository;
import com.airecharge.repository.OrderRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class KcOrderController {
    private final OrderRepository orders;
    private final CardKeyRepository cards;
    private final KcClient kc;
    private final com.airecharge.service.OrderAccess access;

    public record Code(@NotBlank @Pattern(regexp="KC-[A-HJ-NP-Z2-9]{26}") String code) {}

    @PostMapping("/user/kc/lookup")
    public ApiResponse<?> lookup(@Valid @RequestBody Code input) {
        UUID user = RequestContext.getUserId();
        if (user == null) throw bad("请登录下单账号");
        var matches = cards.ownedCodeOrders(user, input.code(), org.springframework.data.domain.PageRequest.of(0, 2));
        if (matches.size() != 1) throw bad("无法定位卡密，请从原订单查看交付记录");
        var match = matches.getFirst();
        return ApiResponse.success(Map.of("orderId", match.getOrderId(), "title", match.getProductTitle(),
                "spec", java.util.Objects.toString(match.getSpecName(), "")));
    }

    @PostMapping({"/user/kc/orders/{orderId}/redeem", "/orders/{orderId}/kc/redeem"})
    public ApiResponse<?> redeem(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("status", kc.redeem(card.getContent(), card.getId())));
    }

    @PostMapping({"/user/kc/orders/{orderId}/result", "/orders/{orderId}/kc/result"})
    public ApiResponse<?> result(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("status", kc.result(card.getId())));
    }

    @PostMapping({"/user/kc/orders/{orderId}/authorization", "/orders/{orderId}/kc/authorization"})
    public ApiResponse<?> authorization(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("authorizationUrl", kc.authorization(card.getId())));
    }

    private CardKey ownedDelivery(UUID orderId, String code) {
        if (orders.findById(orderId).filter(o -> o.getStatus() == OrderStatus.DELIVERED && access.canRedeem(o))
                .isEmpty()) throw bad("未找到已交付卡密");
        return cards.deliveredCustomerKeys(orderId).stream().filter(c -> code.equals(c.getContent()))
                .findFirst().orElseThrow(() -> bad("未找到已交付卡密"));
    }
}
