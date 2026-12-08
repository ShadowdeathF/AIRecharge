package com.airecharge.wallet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.airecharge.constant.OrderStatus;
import com.airecharge.entity.*;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.airecharge.service.*;
import com.airecharge.service.impl.PaymentServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@SpringBootTest(
        properties =
                "spring.datasource.url=jdbc:h2:mem:checkout_durability;DB_CLOSE_DELAY=-1;MODE=PostgreSQL")
class GatewayCheckoutDurabilityTests {
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired com.airecharge.utils.JwtUtils jwt;
    @Autowired OrderService checkout;
    @Autowired UserRepository users;
    @Autowired OrderRepository orders;
    @Autowired OrderItemRepository items;
    @Autowired ProductRepository products;
    @Autowired CardKeyRepository keys;
    @Autowired CartService carts;
    @Autowired CartItemRepository cartItems;
    @Autowired PaymentChannelRepository channels;
    @Autowired TransactionTemplate transactions;
    @MockBean PaymentServiceImpl gateway;
    String method;
    UUID productId;
    List<UUID> accepted;

    private void checkReceipt(String key, String type, String token, String session, UUID expected)
            throws Exception {
        var lookup =
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                "/orders/checkout-receipt")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(
                                json.writeValueAsBytes(
                                        Map.of(
                                                "idempotency_key",
                                                key,
                                                "order_type",
                                                type,
                                                "payment_method",
                                                method)));
        if (token != null) lookup.header("Authorization", "Bearer " + token);
        if (session != null) lookup.header("X-Session-Token", session);
        var response = mvc.perform(lookup).andReturn().getResponse();
        assertEquals(expected == null ? 404 : 200, response.getStatus());
        if (expected != null) {
            var data = json.readTree(response.getContentAsByteArray()).path("data");
            assertEquals(1, data.size());
            assertEquals(expected.toString(), data.path("order_id").asText());
        }
    }

    @BeforeEach
    void fixtures() {
        method = "fixture-" + UUID.randomUUID();
        var channel = new PaymentChannel();
        channel.setChannelCode(method);
        channel.setChannelName("Gateway fixture");
        channels.save(channel);
        var product = new Product();
        product.setCategoryId(UUID.randomUUID());
        product.setTitle("Fixture");
        product.setBasePrice(new BigDecimal("12.34"));
        products.save(product);
        productId = product.getId();
        var card = new CardKey();
        card.setProductId(productId);
        card.setContent("TEST-ONLY-" + UUID.randomUUID());
        keys.save(card);
        accepted = new ArrayList<>();
        var independent = new TransactionTemplate(transactions.getTransactionManager());
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        when(gateway.createPayment(any(), eq(method), any(), nullable(String.class)))
                .thenAnswer(
                        call -> {
                            UUID id = call.getArgument(0);
                            // The separate connection represents a callback arriving while the
                            // outbound HTTP call is still active.
                            independent.executeWithoutResult(
                                    tx -> {
                                        assertTrue(
                                                orders.findById(id).isPresent(),
                                                "merchant order is visible before the gateway"
                                                        + " accepts");
                                        assertEquals(1, items.findByOrderId(id).size());
                                    });
                            accepted.add(id);
                            if (accepted.size() == 1)
                                throw new BusinessException(
                                        50001, "Fixture: accepted, response lost");
                            return Map.of(
                                    "order_id",
                                    id,
                                    "payment_url",
                                    "https://gateway.example.test/checkout");
                        });
    }

    @Test
    void directPurchaseRecoversAfterAcceptanceAndNeverReopensAPaidOrder() throws Exception {
        var user = new User();
        user.setUsername("fixture-" + UUID.randomUUID());
        user.setEmail(user.getUsername() + "@example.test");
        user.setPasswordHash("test");
        users.save(user);
        var input =
                Map.<String, Object>of(
                        "product_id",
                        productId.toString(),
                        "quantity",
                        1,
                        "payment_method",
                        method,
                        "email",
                        user.getEmail(),
                        "idempotency_key",
                        UUID.randomUUID().toString());
        assertThrows(
                BusinessException.class,
                () -> checkout.createDirectOrder(input, user.getId(), "127.0.0.1", null));
        var committed = orders.findById(accepted.getFirst()).orElseThrow();
        assertEquals(OrderStatus.PENDING, committed.getStatus());
        String key = (String) input.get("idempotency_key");
        String token = jwt.generateToken(user.getId(), user.getUsername(), "USER");
        checkReceipt(key, "DIRECT", token, null, committed.getId());
        checkReceipt(key, "DIRECT", null, "someone-else", null);
        var retry = checkout.createDirectOrder(input, user.getId(), "127.0.0.1", null);
        assertEquals(committed.getId(), ((Map<?, ?>) retry.get("order")).get("id"));
        assertEquals(List.of(committed.getId(), committed.getId()), accepted);
        committed.setStatus(OrderStatus.PAID);
        committed.setPaidAt(LocalDateTime.now());
        orders.save(committed);
        assertEquals(
                "PAID",
                ((Map<?, ?>)
                                checkout.createDirectOrder(input, user.getId(), "127.0.0.1", null)
                                        .get("order"))
                        .get("status"));
        assertEquals(2, accepted.size());
    }

    @Test
    void guestCartRetryCanRecoverItsCommittedOrderAfterCartIsConsumed() throws Exception {
        String session = UUID.randomUUID().toString();
        carts.addItem(null, session, Map.of("product_id", productId.toString(), "quantity", 1));
        var input =
                Map.<String, Object>of(
                        "payment_method",
                        method,
                        "email",
                        "cart@example.test",
                        "idempotency_key",
                        UUID.randomUUID().toString());
        assertThrows(
                BusinessException.class,
                () -> checkout.createCartOrder(input, null, "127.0.0.1", session));
        assertTrue(cartItems.findBySessionToken(session).isEmpty());
        UUID orderId = accepted.getFirst();
        String key = (String) input.get("idempotency_key");
        checkReceipt(key, "CART", null, session, orderId);
        checkReceipt(key, "CART", null, null, null);
        checkReceipt(key, "CART", null, "wrong", null);
        checkReceipt(key, "DIRECT", null, session, null);
        checkReceipt(UUID.randomUUID().toString(), "CART", null, session, null);
        assertEquals(1, accepted.size());
        assertThrows(
                BusinessException.class,
                () -> checkout.createCartOrder(input, null, "127.0.0.1", "other-session"));
        assertEquals(
                orderId,
                ((Map<?, ?>)
                                checkout.createCartOrder(input, null, "127.0.0.1", session)
                                        .get("order"))
                        .get("id"));
        var pending = orders.findById(orderId).orElseThrow();
        pending.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        orders.save(pending);
        assertEquals(
                "EXPIRED",
                ((Map<?, ?>)
                                checkout.createCartOrder(input, null, "127.0.0.1", session)
                                        .get("order"))
                        .get("status"));
        assertEquals(List.of(orderId, orderId), accepted);
    }
}
