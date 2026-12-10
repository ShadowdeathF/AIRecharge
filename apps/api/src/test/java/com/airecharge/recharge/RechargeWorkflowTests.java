package com.airecharge.recharge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.airecharge.constant.*;
import com.airecharge.entity.*;
import com.airecharge.entity.Order;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.*;
import com.airecharge.service.DeliverService;
import com.airecharge.service.EmailService;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.*;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:recharge-tests;DB_CLOSE_DELAY=-1",
            "recharge.enabled=true",
            "payment.mock-enabled=true",
            "RECHARGE_TOKEN_KEY=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "recharge.dispatch-initial-ms=3600000",
            "recharge.mail-initial-ms=3600000",
            "spring.mail.username=mail@example.invalid",
            "mail.enabled=true"
        })
class RechargeWorkflowTests {
    @Autowired EntityManager em;
    @Autowired TransactionTemplate tx;
    @Autowired OrderRepository orders;
    @Autowired CardKeyRepository cards;
    @Autowired RechargeTasks tasks;
    @Autowired DeliverService delivery;
    @Autowired RechargeDispatch dispatch;
    @Autowired RechargeWorkflow workflow;
    @Autowired ProviderService providers;
    @Autowired FulfillmentCatalog catalog;
    @Autowired com.airecharge.service.ProductService products;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired MailNotices notices;
    @Autowired NotificationService notifications;
    @Autowired MockRedemptions mockJobs;
    @SpyBean MockRechargeProvider mock;
    @MockBean JavaMailSender mail;
    @Autowired EmailService legacyMail;
    @Autowired com.airecharge.service.AdminCardKeyService adminKeys;

    record Purchase(UUID order, UUID user, UUID product, UUID card, String secret) {}

    @BeforeEach
    void enable() {
        providers.configure("MOCK", new ProviderService.Settings(true, 5, 10, 16));
    }

    private Purchase purchase(String plan, boolean withKey, boolean mixed) {
        return tx.execute(
                s -> {
                    Product p = new Product();
                    p.setTitle("Test subscription");
                    p.setCategoryId(UUID.randomUUID());
                    p.setBasePrice(BigDecimal.TEN);
                    p.setFulfillmentMode("AUTO_RECHARGE");
                    p.setProviderCode("MOCK");
                    p.setUpstreamPlan(plan);
                    em.persist(p);
                    UUID user = UUID.randomUUID();
                    var o = paid(user);
                    var line = line(o, p);
                    catalog.snapshot(line, p, user, "wallet");
                    em.persist(line);
                    String secret = "TEST-" + UUID.randomUUID();
                    var card = withKey ? card(p.getId(), secret, "MOCK") : null;
                    if (mixed) {
                        Product other = new Product();
                        other.setTitle("Test legacy");
                        other.setCategoryId(UUID.randomUUID());
                        other.setBasePrice(BigDecimal.ONE);
                        em.persist(other);
                        em.persist(line(o, other));
                        card(other.getId(), "customer-delivery-" + o.getId(), null);
                    }
                    return new Purchase(
                            o.getId(), user, p.getId(), card == null ? null : card.getId(), secret);
                });
    }

    private Order paid(UUID user) {
        var o = new Order();
        o.setUserId(user);
        o.setOrderType(OrderType.CART);
        o.setStatus(OrderStatus.PAID);
        o.setActualAmount(BigDecimal.TEN);
        o.setPaidAt(LocalDateTime.now());
        o.setPaymentMethod("wallet");
        o.setEmail("mock@example.invalid");
        em.persist(o);
        return o;
    }

    private OrderItem line(Order order, Product p) {
        var l = new OrderItem();
        l.setOrderId(order.getId());
        l.setProductId(p.getId());
        l.setProductTitle(p.getTitle());
        l.setQuantity(1);
        l.setUnitPrice(BigDecimal.TEN);
        l.setSubtotal(BigDecimal.TEN);
        return l;
    }

    private CardKey card(UUID product, String value, String provider) {
        var k = new CardKey();
        k.setProductId(product);
        k.setContent(value);
        k.setProviderCode(provider);
        em.persist(k);
        return k;
    }

    private String deliver(UUID order) {
        return delivery.deliverOrders(Map.of("order_ids", List.of(order.toString()))).toString();
    }

    private RechargeTask only(UUID order) {
        var found = tasks.findByOrderIdOrderByCreatedAtAsc(order);
        assertEquals(1, found.size());
        return found.getFirst();
    }

    private RechargeTask step(UUID id) {
        tx.executeWithoutResult(
                s -> {
                    var t = tasks.lock(id).orElseThrow();
                    t.setNextPoll(LocalDateTime.now().minusSeconds(1));
                });
        dispatch.advance(id);
        return tasks.findById(id).orElseThrow();
    }

    private RechargeTask queued(Purchase purchase) {
        deliver(purchase.order());
        var t = only(purchase.order());
        assertEquals("WAIT_AUTHORIZATION", t.getStatus());
        assertThrows(
                BusinessException.class, () -> workflow.authorize(t.getId(), UUID.randomUUID()));
        workflow.authorize(t.getId(), purchase.user());
        var queued = step(t.getId());
        assertEquals("QUEUED", queued.getStatus());
        return queued;
    }

    private RechargeTask start(Purchase purchase) {
        var t = queued(purchase);
        var submitted = step(t.getId());
        assertEquals("PROCESSING", submitted.getStatus());
        assertNotNull(submitted.getUpstreamId());
        assertNotEquals("mock-result-" + submitted.getRequestKey(), submitted.getSealedResult());
        return submitted;
    }

    @Test
    void mixedCartRecoverySeparatesPaidFromActiveAndNeverExposesInternalCard() throws Exception {
        var p = purchase("mock-verify", true, true);
        var t = start(p);
        String key = t.getRequestKey();
        assertEquals(t.getId(), only(p.order()).getId());
        var verifying = step(t.getId());
        assertEquals("VERIFYING", verifying.getStatus());
        assertNull(verifying.getSealedVerification());
        assertNotNull(verifying.getVerificationExpiresAt());
        assertEquals("VERIFYING", step(t.getId()).getStatus());
        assertThrows(
                BusinessException.class,
                () -> workflow.confirmMockVerification(t.getId(), UUID.randomUUID()));
        workflow.confirmMockVerification(t.getId(), p.user());
        // Simulate a restart after upstream acceptance and a lost result token.
        tx.executeWithoutResult(s -> tasks.lock(t.getId()).orElseThrow().setSealedResult(null));
        var pending = step(t.getId());
        assertEquals("ENTITLEMENT_PENDING", pending.getStatus());
        assertEquals("paid", pending.getUpstreamPaymentState());
        assertEquals(OrderStatus.PAID, orders.findById(p.order()).orElseThrow().getStatus());
        assertEquals("COMPLETED", step(t.getId()).getStatus());
        String delivered = deliver(p.order());
        assertTrue(delivered.contains("customer-delivery-"));
        assertFalse(delivered.contains(p.secret()));
        assertFalse(delivery.exportCardKeys(p.order()).contains(p.secret()));
        assertEquals(1, cards.deliveredCustomerKeys(p.order()).size());
        assertEquals(CardKeyStatus.USED, cards.findById(p.card()).orElseThrow().getStatus());
        assertEquals(key, only(p.order()).getRequestKey());
        assertTrue(mockJobs.existsById(key));
        assertTrue(notices.existsByEventKey("cdk-delivery:" + p.order()));
        assertFalse(adminKeys.getCardKeysByOrder(p.order()).toString().contains(p.secret()));
        assertFalse(
                adminKeys
                        .listCardKeys(p.product(), null, 1, 10)
                        .getList()
                        .toString()
                        .contains(p.secret()));
        var mime =
                new jakarta.mail.internet.MimeMessage(
                        jakarta.mail.Session.getInstance(new Properties()));
        when(mail.createMimeMessage()).thenReturn(mime);
        legacyMail.sendDeliveryEmail(p.order());
        verify(mail).send(mime);
        String html = mailText(mime);
        assertTrue(html.contains("customer-delivery-"));
        assertFalse(html.contains(p.secret()));
    }

    @Test
    void failedAndExplicitlyUnpaidCanReleaseWhilePausedKeepsStockInReview() {
        var p = purchase("mock-fail", true, false);
        var failed = start(p);
        assertEquals("FAILED", step(failed.getId()).getStatus());
        var card = cards.findById(p.card()).orElseThrow();
        assertNull(card.getOrderId());
        assertEquals(CardKeyStatus.AVAILABLE, card.getStatus());
        var suspended = purchase("mock-paused", true, false);
        var paused = start(suspended);
        var review = step(paused.getId());
        assertEquals("MANUAL_REVIEW", review.getStatus());
        assertNull(review.getNextPoll());
        assertEquals(
                CardKeyStatus.REVIEW, cards.findById(suspended.card()).orElseThrow().getStatus());
        workflow.review(review.getId(), "RELEASE", "已联系供应商", UUID.randomUUID());
        assertEquals("MANUAL_REVIEW", step(review.getId()).getStatus());
        assertEquals(
                CardKeyStatus.REVIEW, cards.findById(suspended.card()).orElseThrow().getStatus());
    }

    @Test
    void conflictingAuthorizationAndStockout() {
        var p = purchase("mock-active", false, false);
        deliver(p.order());
        var t = only(p.order());
        assertNull(t.getCardId());
        assertEquals("MANUAL_REVIEW", t.getStatus());
        tx.executeWithoutResult(s -> card(p.product(), p.secret(), "MOCK"));
        workflow.review(t.getId(), "RESTOCK", "已补货", UUID.randomUUID());
        workflow.authorize(t.getId(), p.user());
        var blocked = step(t.getId());
        assertEquals("MANUAL_REVIEW", blocked.getStatus());
        assertFalse(blocked.isSubmissionStarted());
        assertEquals("already_active", blocked.getFailureMessage());
    }

    @Test
    void timeoutAndRateLimitRetainRequestKeyAndRecoverViaSafeLookup() {
        var p = purchase("mock-success", true, false);
        var t = start(p);
        doThrow(new RechargeProvider.Failure("network_or_protocol_error", "req-timeout", 0, true))
                .doThrow(new RechargeProvider.Failure("rate_limited", "req-limit", 120, true))
                .doCallRealMethod()
                .when(mock)
                .result(any(), anyString());
        var timeout = step(t.getId());
        assertEquals(1, timeout.getRetryCount());
        var limited = step(t.getId());
        assertTrue(limited.getNextPoll().isAfter(LocalDateTime.now().plusSeconds(115)));
        assertEquals(t.getRequestKey(), limited.getRequestKey());
        assertEquals("req-limit", limited.getRequestId());
        tx.executeWithoutResult(s -> em.find(ProviderConfig.class, "MOCK").setRetryAfter(null));
        assertEquals("PROCESSING", step(t.getId()).getStatus());
        assertTrue(mockJobs.existsById(t.getRequestKey()));
    }

    private void endRetryAfter() {
        tx.executeWithoutResult(s -> em.find(ProviderConfig.class, "MOCK").setRetryAfter(null));
    }

    @Test
    void submitRateLimitChecksOriginalBeforeRenewingExpiredPreflightAndReusingTheRequestKey() {
        var p = purchase("mock-success", true, false);
        var t = queued(p);
        doThrow(new RechargeProvider.RateLimited("submit-limit", 120))
                .doCallRealMethod()
                .when(mock)
                .redeem(any(), anyString());
        var rejected = step(t.getId());
        assertTrue(rejected.isSubmissionRateLimited());
        assertNull(rejected.getUpstreamId());
        assertTrue(rejected.getNextPoll().isAfter(LocalDateTime.now().plusSeconds(115)));
        step(t.getId());
        verify(mock, never()).checkRateLimitedSubmission(any());
        endRetryAfter();
        tx.executeWithoutResult(
                s ->
                        tasks.lock(t.getId())
                                .orElseThrow()
                                .setPreflightExpires(LocalDateTime.now().minusSeconds(1)));
        assertEquals("CHECKING", step(t.getId()).getStatus());
        assertEquals(CardKeyStatus.LOCKED, cards.findById(p.card()).orElseThrow().getStatus());
        verify(mock, times(1)).redeem(any(), anyString());
        assertEquals("QUEUED", step(t.getId()).getStatus());
        var accepted = step(t.getId());
        assertEquals(t.getRequestKey(), accepted.getUpstreamId());
        assertFalse(accepted.isSubmissionRateLimited());
        verify(mock, times(2))
                .redeem(argThat(c -> t.getRequestKey().equals(c.requestKey())), anyString());
        assertTrue(mockJobs.existsById(t.getRequestKey()));
    }

    @Test
    void submitRateLimitKeepsOriginalValidTicketOrContinuesAnAlreadyAcceptedRequest() {
        var t = queued(purchase("mock-success", true, false));
        doThrow(new RechargeProvider.RateLimited("limit", 60))
                .doCallRealMethod()
                .when(mock)
                .redeem(any(), anyString());
        step(t.getId());
        endRetryAfter();
        var retry = step(t.getId());
        assertEquals("QUEUED", retry.getStatus());
        assertEquals(t.getSealedPreflight(), retry.getSealedPreflight());
        // Another explicit limit. If the original request is now known, continue polling it.
        doThrow(new RechargeProvider.RateLimited("limit-again", 60))
                .when(mock)
                .redeem(any(), anyString());
        step(t.getId());
        endRetryAfter();
        var original =
                new ProviderResult(
                        t.getRequestKey(),
                        "processing",
                        "unknown",
                        "pending",
                        "processing",
                        35,
                        false,
                        null,
                        null,
                        null,
                        "matching-task");
        doReturn(new RechargeProvider.SubmissionCheck.Found(original))
                .when(mock)
                .checkRateLimitedSubmission(any());
        var found = step(t.getId());
        assertEquals("PROCESSING", found.getStatus());
        assertEquals(t.getRequestKey(), found.getUpstreamId());
        assertTrue(found.isSubmissionStarted());
        assertFalse(found.isSubmissionRateLimited());
        verify(mock, times(2)).redeem(any(), anyString());
    }

    @Test
    void ambiguousSubmitTimeoutOrIndeterminateInventoryNeverPermitsAnotherRedemption() {
        var first = queued(purchase("mock-success", true, false));
        doThrow(new RechargeProvider.Failure("network_or_protocol_error", "uncertain", 0, true))
                .when(mock)
                .redeem(any(), anyString());
        assertFalse(step(first.getId()).isSubmissionRateLimited());
        assertEquals("MANUAL_REVIEW", step(first.getId()).getStatus());
        verify(mock, never()).checkRateLimitedSubmission(any());
        var second = queued(purchase("mock-success", true, false));
        doThrow(new RechargeProvider.RateLimited("limit", 90))
                .when(mock)
                .redeem(any(), anyString());
        step(second.getId());
        endRetryAfter();
        doReturn(List.of(new RechargeProvider.Stock("processing", false)))
                .when(mock)
                .batch(anyList(), anyInt());
        var uncertain = step(second.getId());
        assertEquals("MANUAL_REVIEW", uncertain.getStatus());
        assertFalse(uncertain.isSubmissionRateLimited());
        assertNull(uncertain.getNextPoll());
        verify(mock, times(2)).redeem(any(), anyString());
    }

    @Test
    void multiUnitOrderUsesDistinctKeysAndKeepsAnImmutableDeliveryMode() {
        var p = purchase("mock-success", true, false);
        tx.executeWithoutResult(
                s -> {
                    var line =
                            em.createQuery(
                                            "select i from OrderItem i where i.orderId=:id",
                                            OrderItem.class)
                                    .setParameter("id", p.order())
                                    .getSingleResult();
                    line.setQuantity(3);
                    card(p.product(), "TEST-" + UUID.randomUUID(), "MOCK");
                    em.find(Product.class, p.product()).setFulfillmentMode("CDK_DELIVERY");
                });
        deliver(p.order());
        deliver(p.order());
        var units = tasks.findByOrderIdOrderByCreatedAtAsc(p.order());
        assertEquals(3, units.size());
        assertEquals(
                2,
                units.stream()
                        .map(RechargeTask::getCardId)
                        .filter(Objects::nonNull)
                        .distinct()
                        .count());
        assertEquals(1, units.stream().filter(t -> "MANUAL_REVIEW".equals(t.getStatus())).count());
        assertTrue(cards.deliveredCustomerKeys(p.order()).isEmpty());
    }

    @Test
    void competingOrdersCanOnlyReserveOneKey() throws Exception {
        var p = purchase("mock-success", true, false);
        UUID other =
                tx.execute(
                        s -> {
                            var o = paid(UUID.randomUUID());
                            var product = em.find(Product.class, p.product());
                            var l = line(o, product);
                            catalog.snapshot(l, product, o.getUserId(), "mock");
                            em.persist(l);
                            return o.getId();
                        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var a =
                    pool.submit(
                            () -> {
                                start.await();
                                return deliver(p.order());
                            });
            var b =
                    pool.submit(
                            () -> {
                                start.await();
                                return deliver(other);
                            });
            start.countDown();
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        }
        var allocated = List.of(only(p.order()), only(other));
        assertEquals(1, allocated.stream().filter(t -> p.card().equals(t.getCardId())).count());
        assertEquals(
                1, allocated.stream().filter(t -> "MANUAL_REVIEW".equals(t.getStatus())).count());
    }

    @Test
    void paidOrderIsDiscoveredWithoutBrowserAndExpiredPreflightRunsAgain() {
        var p = purchase("mock-success", true, false);
        dispatch.tick();
        var t = only(p.order());
        assertEquals("WAIT_AUTHORIZATION", t.getStatus());
        workflow.authorize(t.getId(), p.user());
        assertEquals("QUEUED", step(t.getId()).getStatus());
        tx.executeWithoutResult(
                s ->
                        tasks.lock(t.getId())
                                .orElseThrow()
                                .setPreflightExpires(LocalDateTime.now().minusSeconds(1)));
        assertEquals("CHECKING", step(t.getId()).getStatus());
        assertFalse(mockJobs.existsById(t.getRequestKey()));
    }

    @Test
    void manualDeliveryRequiresAnAdministratorConfirmationAndNoInternalKey() {
        UUID id =
                tx.execute(
                        s -> {
                            Product p = new Product();
                            p.setCategoryId(UUID.randomUUID());
                            p.setTitle("人工服务");
                            p.setBasePrice(BigDecimal.ONE);
                            p.setFulfillmentMode("MANUAL_DELIVERY");
                            em.persist(p);
                            Order o = paid(UUID.randomUUID());
                            OrderItem line = line(o, p);
                            catalog.snapshot(line, p, o.getUserId(), "wallet");
                            em.persist(line);
                            return o.getId();
                        });
        deliver(id);
        var t = only(id);
        assertNull(t.getCardId());
        assertEquals("MANUAL_REVIEW", t.getStatus());
        workflow.review(t.getId(), "COMPLETE_MANUAL", "人工确认权益已生效", UUID.randomUUID());
        assertTrue(deliver(id).contains("DELIVERED"));
        assertFalse(notices.existsByEventKey("cdk-delivery:" + id));
    }

    @Test
    void publicAvailabilityDistinguishesSupplierStockFromCheckoutAndResolvesEachSpec() {
        var purchase = purchase("mock-success", true, false);
        tx.executeWithoutResult(txStatus -> {
            Product p = em.find(Product.class, purchase.product());
            var single = json.valueToTree(products.getProductDetail(p.getId())).path("purchase_availability");
            assertTrue(single.path("available").asBoolean());
            assertTrue(single.path("requires_login").asBoolean());
            assertEquals("mock", single.path("payment_methods").get(0).asText());
            p.setSpecEnabled(true);
            p.setProviderCode("AI_CLUB");
            ProductSpec direct = new ProductSpec();
            direct.setName("直充");
            direct.setProductId(p.getId());
            direct.setPrice(BigDecimal.TEN);
            em.persist(direct);
            ProductSpec cdk = new ProductSpec();
            cdk.setName("兑换码");
            cdk.setSortOrder(1);
            cdk.setFulfillmentMode(FulfillmentCatalog.CDK);
            cdk.setProductId(p.getId());
            cdk.setPrice(BigDecimal.TEN);
            em.persist(cdk);
            CardKey inventory = new CardKey();
            inventory.setContent(UUID.randomUUID().toString());
            inventory.setProductId(p.getId());
            inventory.setSpecId(direct.getId());
            inventory.setProviderCode("AI_CLUB");
            em.persist(inventory);
            var detail = json.valueToTree(products.getProductDetail(p.getId()));
            assertFalse(detail.path("has_purchasable_option").asBoolean(true));
            var aggregate = detail.path("purchase_availability");
            var closed = detail.path("specs").get(0);
            var open = detail.path("specs").get(1).path("purchase_availability");
            assertTrue(aggregate.path("available").asBoolean());
            assertFalse(aggregate.path("requires_login").asBoolean(true));
            assertTrue(aggregate.path("payment_methods").isNull());
            assertEquals(1, closed.path("stock_available").asInt());
            assertFalse(closed.path("purchase_availability").path("available").asBoolean(true));
            assertFalse(closed.path("purchase_availability").path("reason").asText().isBlank());
            assertTrue(open.path("available").asBoolean());
            assertFalse(open.path("requires_login").asBoolean(true));
            txStatus.setRollbackOnly();
        });
    }

    @Test
    void testSupplierRejectsRealMoneyAndGuestAuthorizations() {
        var p = purchase("mock-success", true, false);
        tx.executeWithoutResult(
                s -> {
                    var product = em.find(Product.class, p.product());
                    var line = new OrderItem();
                    assertThrows(
                            BusinessException.class,
                            () -> catalog.snapshot(line, product, p.user(), "alipay"));
                    assertThrows(
                            BusinessException.class,
                            () -> catalog.snapshot(line, product, null, "mock"));
                    product.setProviderCode("AI_CLUB");
                    assertThrows(
                            BusinessException.class,
                            () -> catalog.snapshot(line, product, p.user(), "mock"));
                    s.setRollbackOnly();
                });
    }

    @Test
    void batchReconciliationHidesCodesAndQuarantinesUnavailableStock() {
        var p = purchase("mock-success", true, false);
        doReturn(List.of(new RechargeProvider.Stock("used", false)))
                .when(mock)
                .batch(anyList(), anyInt());
        var report = providers.reconcile("MOCK", List.of(p.card()));
        assertEquals("REVIEW", report.getFirst().get("status"));
        assertFalse(report.toString().contains(p.secret()));
        var inventory = providers.inventory("MOCK", p.product(), null, CardKeyStatus.REVIEW, 1, 10);
        assertEquals(1, inventory.size());
        assertFalse(inventory.toString().contains(p.secret()));
        assertThrows(
                BusinessException.class, () -> providers.reconcile("AI_CLUB", List.of(p.card())));
    }

    private String mailText(jakarta.mail.Part part) throws Exception {
        if (part.getContent() instanceof String text) return text;
        if (part.getContent() instanceof jakarta.mail.Multipart parts) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < parts.getCount(); i++) text.append(mailText(parts.getBodyPart(i)));
            return text.toString();
        }
        return "";
    }

    @Test
    void expiredVerificationCanOnlyReleaseAfterTheSupplierConfirmsNoCharge() {
        var p = purchase("mock-verify", true, false);
        var t = start(p);
        assertEquals("VERIFYING", step(t.getId()).getStatus());
        assertThrows(BusinessException.class, () -> cancel(p));
        tx.executeWithoutResult(
                s ->
                        mockJobs.findById(t.getRequestKey())
                                .orElseThrow()
                                .setVerificationExpires(java.time.Instant.now().minusSeconds(1)));
        assertThrows(
                BusinessException.class,
                () -> workflow.confirmMockVerification(t.getId(), p.user()));
        var failed = step(t.getId());
        assertEquals("FAILED", failed.getStatus());
        assertEquals("unpaid", failed.getUpstreamPaymentState());
        cancel(p);
        assertEquals("CLOSED", only(p.order()).getStatus());
    }

    private void cancel(Purchase p) {
        tx.executeWithoutResult(
                s ->
                        workflow.cancelForRefund(
                                orders.findByIdForUpdate(p.order()).orElseThrow(),
                                UUID.randomUUID()));
    }

    @Test
    void unsubmittedReservationsRefundOnlyAfterTheSupplierConfirmsAvailable() {
        var p = purchase("mock-success", true, false);
        deliver(p.order());
        doReturn(List.of(new RechargeProvider.Stock("processing", false)))
                .doCallRealMethod()
                .when(mock)
                .batch(anyList(), anyInt());
        assertThrows(BusinessException.class, () -> cancel(p));
        assertEquals(CardKeyStatus.LOCKED, cards.findById(p.card()).orElseThrow().getStatus());
        cancel(p);
        assertEquals("CLOSED", only(p.order()).getStatus());
        assertNull(only(p.order()).getNextPoll());
        assertNull(cards.findById(p.card()).orElseThrow().getOrderId());
        assertEquals(CardKeyStatus.AVAILABLE, cards.findById(p.card()).orElseThrow().getStatus());
    }

    @Test
    void eligibleAccountSnapshotAndRepeatAuthorizationAreScopedToTheSimulatedTask() {
        var p = purchase("mock-email", true, false);
        deliver(p.order());
        var id = only(p.order()).getId();
        workflow.authorize(id, p.user());
        var rejected = step(id);
        assertEquals("WAIT_AUTHORIZATION", rejected.getStatus());
        assertTrue(rejected.getMaskedAccount().endsWith("***@example.invalid"));
        assertFalse(rejected.getEligibilityChecks().getEmailVerified());
        assertTrue(rejected.getEligibilityChecks().getPersonalAccount());
        assertFalse(rejected.getEligibilityChecks().getActiveSubscription());
        assertFalse(rejected.getEligibilityChecks().getGracePeriod());
        assertFalse(rejected.getEligibilityChecks().getAccountRestricted());
        assertFalse(rejected.getEligibilityChecks().getTaskInProgress());
        workflow.authorize(id, p.user());
        var eligible = step(id);
        assertEquals("QUEUED", eligible.getStatus());
        assertTrue(eligible.getEligibilityChecks().getEmailVerified());
        assertEquals(2, eligible.getAuthorizationAttempt());
        assertEquals(rejected.getRequestKey(), eligible.getRequestKey());
    }

    @Test
    void mockProviderReplaysOnlyTheSameRequestAndTicket() {
        var ctx =
                new RechargeProvider.Context(
                        UUID.randomUUID().toString(), "TEST-" + UUID.randomUUID(), "plus", 10);
        var ticket = mock.preflight(ctx).ticket();
        var first = mock.redeem(ctx, ticket);
        assertEquals(first, mock.redeem(ctx, ticket));
        String otherTicket = mock.preflight(ctx).ticket();
        var error =
                assertThrows(RechargeProvider.Failure.class, () -> mock.redeem(ctx, otherTicket));
        assertEquals("idempotency_conflict", error.code);
    }

    @Test
    void independentMailRetryDoesNotSubmitAnotherTask() {
        String event = "wallet-test:" + UUID.randomUUID();
        notifications.enqueue(event, "example@example.invalid", "充值成功", "测试通知");
        doThrow(new MailSendException("test"))
                .doNothing()
                .when(mail)
                .send(any(org.springframework.mail.SimpleMailMessage.class));
        // Limit this run to the event under test.
        tx.executeWithoutResult(
                s ->
                        em.createQuery(
                                        "update MailNotice n set n.nextAttempt=null where"
                                                + " n.eventKey<>:key")
                                .setParameter("key", event)
                                .executeUpdate());
        notifications.dispatch();
        var n =
                notices.findAll().stream()
                        .filter(v -> event.equals(v.getEventKey()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(1, n.getAttempts());
        assertNull(n.getSentAt());
        assertTrue(n.getNextAttempt().isAfter(LocalDateTime.now()));
        tx.executeWithoutResult(
                s ->
                        notices.lock(n.getId())
                                .orElseThrow()
                                .setNextAttempt(LocalDateTime.now().minusSeconds(1)));
        notifications.dispatch();
        var sent = notices.findById(n.getId()).orElseThrow();
        assertNotNull(sent.getSentAt());
        assertNull(sent.getNextAttempt());
        verify(mock, never()).redeem(any(), anyString());
    }
}
