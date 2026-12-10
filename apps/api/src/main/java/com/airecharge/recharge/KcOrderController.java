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
@RequestMapping("/user/kc/orders/{orderId}")
public class KcOrderController {
    private final OrderRepository orders;
    private final CardKeyRepository cards;
    private final KcClient kc;

    public record Code(@NotBlank @Pattern(regexp="KC-[A-HJ-NP-Z2-9]{26}") String code) {}

    @PostMapping("/redeem")
    public ApiResponse<?> redeem(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("status", kc.redeem(card.getContent(), card.getId())));
    }

    @PostMapping("/result")
    public ApiResponse<?> result(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("status", kc.result(card.getId())));
    }

    @PostMapping("/authorization")
    public ApiResponse<?> authorization(@PathVariable UUID orderId, @Valid @RequestBody Code input) {
        CardKey card = ownedDelivery(orderId, input.code());
        return ApiResponse.success(Map.of("authorizationUrl", kc.authorization(card.getId())));
    }

    private CardKey ownedDelivery(UUID orderId, String code) {
        UUID user = RequestContext.getUserId();
        if (user == null || orders.findById(orderId).filter(o -> user.equals(o.getUserId())
                && o.getStatus() == OrderStatus.DELIVERED).isEmpty()) throw bad("未找到已交付卡密");
        return cards.deliveredCustomerKeys(orderId).stream().filter(c -> code.equals(c.getContent()))
                .findFirst().orElseThrow(() -> bad("未找到已交付卡密"));
    }
}
