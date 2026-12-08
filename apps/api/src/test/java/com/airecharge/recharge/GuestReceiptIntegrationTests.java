package com.airecharge.recharge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.airecharge.constant.*;
import com.airecharge.entity.Order;
import com.airecharge.repository.OrderRepository;
import com.airecharge.service.GuestReceiptService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:guest-receipts;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
            "mail.enabled=true",
            "mail.site-url=https://shop.example.invalid",
            "spring.mail.username=mail@example.invalid",
            "payment.mock-enabled=true",
            "recharge.mail-initial-ms=3600000"
        })
@AutoConfigureMockMvc
class GuestReceiptIntegrationTests {
    @Autowired MockMvc mvc;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;
    @Autowired OrderRepository orders;
    @Autowired GuestReceiptService receipts;
    @Autowired com.airecharge.service.EmailService emailService;
    @Autowired MailNotices notices;
    @Autowired NotificationService notifications;
    @MockBean JavaMailSender mail;

    @Autowired
    @Qualifier("mailScheduler")
    TaskScheduler mailScheduler;

    @Autowired
    @Qualifier("taskScheduler")
    TaskScheduler defaultScheduler;

    private Order purchase(String session, UUID userId) {
        var o = new Order();
        o.setUserId(userId);
        o.setSessionToken(session);
        o.setEmail(UUID.randomUUID() + "@example.invalid");
        o.setOrderType(OrderType.DIRECT);
        o.setPaymentMethod("mock");
        o.setStatus(OrderStatus.PENDING);
        o.setActualAmount(BigDecimal.TEN);
        o.setTotalAmount(BigDecimal.TEN);
        o.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        return orders.saveAndFlush(o);
    }

    private String body(Order order) {
        return "{\"order_ids\":[\"" + order.getId() + "\"]}";
    }

    private String header(Order order) {
        return URI.create(receipts.link(order.getId()))
                .getFragment()
                .substring("receipt=".length());
    }

    @Test
    void freshBrowserCanUseOnlyTheOrderNamedInTheReceipt() throws Exception {
        String session = "existing-device-" + UUID.randomUUID();
        var first = purchase(session, null);
        var other = purchase(session, null);
        var member = purchase(null, UUID.randomUUID());
        db.update(
                "update orders set updated_at=? where id=?",
                java.sql.Timestamp.valueOf(LocalDateTime.now().minusHours(1)),
                first.getId());
        var signed = URI.create(receipts.link(first.getId()));
        assertEquals("orderId=" + first.getId(), signed.getQuery());
        assertFalse(signed.toString().contains(session));
        String key = header(first);
        assertEquals("receipt=" + key, signed.getFragment());
        assertNotEquals(key, header(other));
        assertNull(URI.create(receipts.link(member.getId())).getFragment());
        String url = "/orders/" + first.getId();
        mvc.perform(get(url + "/status")).andExpect(status().is4xxClientError());
        mvc.perform(
                        post("/orders/query")
                                .header("X-Order-Receipt", key)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body(first)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(first.getId().toString()));
        mvc.perform(
                        post("/orders/deliver")
                                .header("X-Order-Receipt", key)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body(first)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status").value("PENDING"));
        mvc.perform(get(url + "/status").header("X-Order-Receipt", key)).andExpect(status().isOk());
        mvc.perform(post(url + "/refresh").header("X-Order-Receipt", key))
                .andExpect(status().isOk());
        mvc.perform(post(url + "/repay").header("X-Order-Receipt", key)).andExpect(status().isOk());
        for (var request :
                List.of(
                        get("/orders/" + other.getId() + "/status"),
                        post("/orders/" + other.getId() + "/repay"),
                        post("/orders/" + other.getId() + "/refresh"),
                        get("/orders/" + other.getId() + "/export"),
                        post("/orders/deliver")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body(other)),
                        post("/orders/query")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"emails\":[\"" + first.getEmail() + "\"]}"),
                        get("/orders/" + member.getId() + "/status"))) {
            mvc.perform(request.header("X-Order-Receipt", key))
                    .andExpect(status().is4xxClientError());
        }
        mvc.perform(get("/orders/" + other.getId() + "/status").header("X-Session-Token", session))
                .andExpect(status().isOk());
        db.update("update orders set status='DELIVERED' where id=?", first.getId());
        mvc.perform(get(url + "/export").header("X-Order-Receipt", key))
                .andExpect(status().isOk())
                .andExpect(
                        content()
                                .string(
                                        org.hamcrest.Matchers.containsString(
                                                first.getId().toString())));
        var legacy = purchase(null, null);
        mvc.perform(get("/orders/" + legacy.getId() + "/status")).andExpect(status().isOk());
    }

    @Test
    void cdkDeliveryMessageContainsAnOrderSpecificRecoveryLink() throws Exception {
        var order = purchase("private-cart-session-" + UUID.randomUUID(), null);
        var mime =
                new jakarta.mail.internet.MimeMessage(
                        jakarta.mail.Session.getInstance(new Properties()));
        when(mail.createMimeMessage()).thenReturn(mime);
        emailService.sendDeliveryEmail(order.getId());
        verify(mail).send(mime);
        String html = mailBody(mime);
        assertTrue(html.contains(receipts.link(order.getId())));
        assertFalse(html.contains(order.getSessionToken()));
    }

    private String mailBody(jakarta.mail.Part p) throws Exception {
        if (p.getContent() instanceof String text) return text;
        if (p.getContent() instanceof jakarta.mail.Multipart parts) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < parts.getCount(); i++) text.append(mailBody(parts.getBodyPart(i)));
            return text.toString();
        }
        return "";
    }

    @Test
    void recoveryUsesOnlyTheOriginalMailboxAndDeduplicatesRequests() throws Exception {
        var guest = purchase("old-browser", null);
        String url = "/orders/" + guest.getId() + "/receipt-email";
        mvc.perform(
                        post(url)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"other@example.invalid\"}"))
                .andExpect(status().isOk());
        long before = notices.count();
        String valid = "{\"email\":\"" + guest.getEmail() + "\"}";
        for (int i = 0; i < 2; i++)
            mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(valid))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").doesNotExist());
        assertEquals(before + 1, notices.count());
        notifications.dispatch();
        var sent = org.mockito.ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, atLeastOnce()).send(sent.capture());
        var receipt =
                sent.getAllValues().stream()
                        .filter(m -> Arrays.equals(new String[] {guest.getEmail()}, m.getTo()))
                        .findFirst()
                        .orElseThrow();
        assertTrue(receipt.getText().contains(receipts.link(guest.getId())));
        assertFalse(receipt.getText().contains("old-browser"));
    }

    @Test
    void stalledSmtpDoesNotBlockThePaymentAndFulfillmentScheduler() throws Exception {
        assertEquals(
                "mailScheduler",
                NotificationService.class
                        .getMethod("dispatch")
                        .getAnnotation(Scheduled.class)
                        .scheduler());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var ran = new CountDownLatch(1);
        String recipient = UUID.randomUUID() + "@example.invalid";
        doAnswer(
                        inv -> {
                            SimpleMailMessage message = inv.getArgument(0);
                            if (Arrays.equals(new String[] {recipient}, message.getTo())) {
                                entered.countDown();
                                assertTrue(release.await(8, TimeUnit.SECONDS));
                            }
                            return null;
                        })
                .when(mail)
                .send(any(SimpleMailMessage.class));
        String eventKey = "test:" + UUID.randomUUID();
        notifications.enqueue(eventKey, recipient, "test", "test");
        // Ensure the one-shot dispatch sees a due row at the database's timestamp precision.
        db.update("update recharge_notification set next_attempt=? where event_key=?",
                java.sql.Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)), eventKey);
        var mailWork = mailScheduler.schedule(notifications::dispatch, Instant.now());
        try {
            assertTrue(entered.await(8, TimeUnit.SECONDS));
            defaultScheduler.schedule(ran::countDown, Instant.now());
            assertTrue(ran.await(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            mailWork.get(5, TimeUnit.SECONDS);
        }
    }
}
