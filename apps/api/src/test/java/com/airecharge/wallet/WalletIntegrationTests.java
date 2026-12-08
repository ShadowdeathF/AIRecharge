package com.airecharge.wallet;

import static org.junit.jupiter.api.Assertions.*;

import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.Order;
import com.airecharge.entity.User;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.service.MockPaymentService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

@SpringBootTest(
        properties = {
            "payment.mock-enabled=true",
            "spring.datasource.url=jdbc:h2:mem:wallet_integration;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;LOCK_TIMEOUT=10000"
        })
class WalletIntegrationTests {
    @Autowired WalletService wallets;
    @Autowired WalletRechargeService recharges;
    @Autowired WalletConfigService settings;
    @Autowired PaidOrderService payments;
    @Autowired MockPaymentService mock;
    @Autowired com.airecharge.invoice.InvoiceService invoices;
    @Autowired WalletFinanceService finance;
    @Autowired com.airecharge.service.OrderService checkout;
    @Autowired com.airecharge.repository.ProductRepository products;
    @Autowired com.airecharge.repository.CardKeyRepository cards;
    @Autowired UserRepository users;
    @Autowired OrderRepository orders;
    @Autowired com.airecharge.repository.OrderItemRepository saleLines;
    @Autowired com.airecharge.recharge.RechargeTasks tasks;
    @Autowired com.airecharge.service.DashboardService dashboard;
    @Autowired com.airecharge.repository.WorkbenchQueryRepository workbench;
    @Autowired com.airecharge.finance.FinanceTradeService financeTrades;
    @Autowired com.airecharge.finance.repository.FinanceTradeRepository tradeRows;

    @Autowired com.airecharge.finance.repository.FinanceAdjustmentRepository adjustments;
    @Autowired com.airecharge.finance.FinanceSupport snapshots;

    @Test
    void deliveredProfitUsesRecordedFeeCostAndSubsequentAuditedCorrections() {
        UUID owner = user();
        var day = java.time.LocalDate.of(2013, 7, 8);
        var order = purchase(owner);
        order.setPaymentMethod("wechat");
        order.setPaymentFeeRate(new BigDecimal("0.010000"));
        order.setPaymentFeeAmount(new BigDecimal("0.70"));
        order.setPaidAt(day.atTime(8, 0));
        order.setDeliveredAt(day.atTime(9, 0));
        order.setStatus(OrderStatus.DELIVERED);
        orders.save(order);
        var trade = financeTrades.syncOrder(order.getId()).trade();
        var line = financeTrades.items(trade).getFirst();
        var historical =
                new com.airecharge.finance.FinanceTradeService.TradeLine(
                        line.key(),
                        line.productId(),
                        line.specId(),
                        line.productTitle(),
                        line.specName(),
                        line.quantity(),
                        line.unitPrice(),
                        new BigDecimal("25.00"),
                        line.quoteId());
        trade.setItemsJson(snapshots.json(java.util.List.of(historical)));
        trade.setCostAmount(new BigDecimal("25.00"));
        tradeRows.save(trade);
        var audit = new com.airecharge.finance.entity.FinanceAdjustment();
        audit.setTradeId(trade.getId());
        audit.setOriginId(UUID.randomUUID());
        audit.setSequenceNumber(1);
        audit.setIncomeDelta(new BigDecimal("-2.00"));
        audit.setCostDelta(new BigDecimal("1.00"));
        audit.setReason("Fixture settlement adjustment");
        audit.setIdempotencyKey(UUID.randomUUID().toString());
        adjustments.save(audit);
        for (var product : java.util.Arrays.asList(null, line.productId())) {
            var report =
                    finance.summary(
                            new WalletFinanceService.Filter(day, day, owner, null, product, null));
            assertEquals(new BigDecimal("70.00"), report.get("actual_receipts"));
            assertEquals(new BigDecimal("68.00"), report.get("sales_revenue"));
            assertEquals(new BigDecimal("26.00"), report.get("procurement_cost"));
            assertEquals(new BigDecimal("42.00"), report.get("gross_profit"));
            assertEquals(new BigDecimal("41.30"), report.get("contribution_profit"));
        }
    }

    @Autowired WalletRepository balances;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;

    @Test
    void disabledUserCannotSpendButAcceptedMoneyAndRefundsStillPostOnce() {
        UUID owner = user(), admin = user();
        settings.save(WalletConfigService.defaults().withEnabled(true), admin);
        wallets.adjust(
                owner, admin, "ADJUST", new BigDecimal("100.00"), "Fixture", UUID.randomUUID());
        var bought = purchase(owner);
        payments.payFromWallet(bought.getId(), owner);
        var top =
                new WalletRechargeService.Input(
                        new BigDecimal("40.00"),
                        "NONE",
                        Map.of(),
                        "mock",
                        UUID.randomUUID().toString(),
                        null);
        UUID topId =
                (UUID)
                        ((Map<?, ?>) recharges.create(owner, top, "127.0.0.1").get("order"))
                                .get("id");
        var disabled = users.findById(owner).orElseThrow();
        disabled.setIsDeleted(1);
        users.save(disabled);

        assertThrows(BusinessException.class, () -> wallets.account(owner));
        assertThrows(BusinessException.class, () -> recharges.create(owner, top, "127.0.0.1"));
        var newPurchase = purchase(owner);
        assertThrows(
                BusinessException.class, () -> payments.payFromWallet(newPurchase.getId(), owner));
        for (int i = 0; i < 2; i++) {
            transactions.executeWithoutResult(
                    tx -> payments.confirmLocked(orders.findByIdForUpdate(topId).orElseThrow()));
            payments.refund(bought.getId(), admin, "用户停用后的售后退款");
        }
        var balance = balances.findById(owner).orElseThrow();
        assertEquals(new BigDecimal("140.00"), balance.getAvailableBalance());
        assertEquals(new BigDecimal("40.00"), balance.getTotalRecharged());
        assertEquals(new BigDecimal("70.00"), balance.getTotalRefunded());
        assertEquals(4, wallets.transactions(owner, 1, 20).getPagination().getTotal());
    }

    UUID user() {
        User user = new User();
        user.setUsername("w" + UUID.randomUUID().toString().substring(0, 16));
        user.setEmail(user.getUsername() + "@example.test");
        user.setPasswordHash("test");
        return users.save(user).getId();
    }

    @Test
    void quotesAreExactAndRejectFractionalCents() {
        var config = WalletConfigService.defaults();
        assertEquals(new BigDecimal("0.00"), config.surcharge(new BigDecimal("1000"), "NONE"));
        assertEquals(new BigDecimal("50.00"), config.surcharge(new BigDecimal("1000"), "NORMAL"));
        assertEquals(new BigDecimal("100.00"), config.surcharge(new BigDecimal("1000"), "SPECIAL"));
        assertThrows(
                BusinessException.class, () -> config.surcharge(new BigDecimal("100.001"), "NONE"));
    }

    @Test
    void topUpCreditsPrincipalOnceAndRequiresOwner() {
        UUID owner = user();
        var config = WalletConfigService.defaults();
        settings.save(config.withEnabled(true), owner);
        var input =
                new WalletRechargeService.Input(
                        new BigDecimal("100.00"),
                        "NONE",
                        Map.of(),
                        "mock",
                        UUID.randomUUID().toString(),
                        null);
        var result = recharges.create(owner, input, "127.0.0.1");
        UUID orderId = (UUID) ((Map<?, ?>) result.get("order")).get("id");
        assertEquals(
                orderId,
                ((Map<?, ?>) recharges.create(owner, input, "127.0.0.1").get("order")).get("id"));
        assertThrows(BusinessException.class, () -> mock.complete(orderId, user(), null));
        mock.complete(orderId, owner, null);
        mock.complete(orderId, owner, null);
        assertEquals(new BigDecimal("100.00"), wallets.account(owner).getAvailableBalance());
        assertEquals(1, wallets.transactions(owner, 1, 20).getPagination().getTotal());
    }

    @Test
    void specialInvoiceKeepsItsQuotedPriceAcrossConfigurationChanges() {
        UUID owner = user();
        var initial = WalletConfigService.defaults().withEnabled(true);
        settings.save(initial, owner);
        var details =
                Map.<String, Object>of(
                        "title",
                        "Fixture Inc",
                        "email",
                        "invoice@example.test",
                        "tax_id",
                        "123456789012345678",
                        "address",
                        "Test Street",
                        "phone",
                        "00000000",
                        "bank_name",
                        "Test Bank",
                        "bank_account",
                        "00000");
        var input =
                new WalletRechargeService.Input(
                        new BigDecimal("1000.00"),
                        "SPECIAL",
                        details,
                        "mock",
                        UUID.randomUUID().toString(),
                        null);
        var result = recharges.create(owner, input, "127.0.0.1");
        UUID order = (UUID) ((Map<?, ?>) result.get("order")).get("id");
        settings.save(
                new WalletConfigService.Config(
                        false,
                        initial.minAmount(),
                        initial.maxAmount(),
                        initial.quickAmounts(),
                        BigDecimal.ZERO,
                        BigDecimal.ZERO),
                owner);
        mock.complete(order, owner, null);
        mock.complete(order, owner, null);
        assertEquals(new BigDecimal("1000.00"), wallets.account(owner).getAvailableBalance());
        var applications = invoices.list(owner, null, 1);
        assertEquals(1, applications.getList().size());
        assertEquals(
                new BigDecimal("1100.00"), applications.getList().getFirst().getRequestedAmount());
        assertEquals(new BigDecimal("100.00"), applications.getList().getFirst().getSurcharge());
    }

    @Test
    void checkoutReturnsThePaidOrderAndReplaysWithoutChargingAgain() {
        UUID owner = user();
        settings.save(WalletConfigService.defaults().withEnabled(true), owner);
        wallets.adjust(owner, owner, "ADJUST", new BigDecimal("100"), "期初余额", UUID.randomUUID());
        var product = new com.airecharge.entity.Product();
        product.setTitle("Fixture");
        product.setCategoryId(UUID.randomUUID());
        product.setBasePrice(new BigDecimal("75.00"));
        products.save(product);
        var card = new com.airecharge.entity.CardKey();
        card.setProductId(product.getId());
        card.setContent("TEST-ONLY-" + UUID.randomUUID());
        cards.save(card);
        var request =
                Map.<String, Object>of(
                        "product_id",
                        product.getId().toString(),
                        "quantity",
                        1,
                        "email",
                        "fixture@example.test",
                        "payment_method",
                        "wallet",
                        "expected_total",
                        "75.00",
                        "idempotency_key",
                        UUID.randomUUID().toString());
        var result = checkout.createDirectOrder(request, owner, "127.0.0.1", null);
        assertEquals("PAID", ((Map<?, ?>) result.get("order")).get("status"));
        assertEquals(
                ((Map<?, ?>) result.get("order")).get("id"),
                ((Map<?, ?>)
                                checkout.createDirectOrder(request, owner, "127.0.0.1", null)
                                        .get("order"))
                        .get("id"));
        assertEquals(new BigDecimal("25.00"), wallets.account(owner).getAvailableBalance());
        var today = java.time.LocalDate.now();
        var totals =
                finance.summary(
                        new WalletFinanceService.Filter(today, today, owner, null, null, null));
        assertEquals(0, ((BigDecimal) totals.get("actual_receipts")).signum());
        assertEquals(0, ((BigDecimal) totals.get("sales_revenue")).signum());
        assertEquals(new BigDecimal("75.00"), totals.get("consumed_amount"));
    }

    @Test
    void freezesAndAdjustmentsRequireAReasonAndPersistOneEntryPerRequest() {
        UUID owner = user(), request = UUID.randomUUID();
        wallets.adjust(owner, owner, "ADJUST", new BigDecimal("80.00"), "测试调整", request);
        wallets.adjust(owner, owner, "ADJUST", new BigDecimal("80.00"), "测试调整", request);
        assertThrows(
                BusinessException.class,
                () ->
                        wallets.adjust(
                                owner, owner, "ADJUST", new BigDecimal("90.00"), "测试调整", request));
        wallets.adjust(owner, owner, "FREEZE", new BigDecimal("30.00"), "售后核实", UUID.randomUUID());
        assertEquals(new BigDecimal("50.00"), wallets.account(owner).getAvailableBalance());
        assertThrows(
                BusinessException.class,
                () ->
                        wallets.adjust(
                                owner,
                                owner,
                                "UNFREEZE",
                                new BigDecimal("50.00"),
                                "解除",
                                UUID.randomUUID()));
        wallets.adjust(owner, owner, "UNFREEZE", new BigDecimal("30.00"), "解除", UUID.randomUUID());
        assertEquals(new BigDecimal("80.00"), wallets.account(owner).getAvailableBalance());
        assertEquals(0, wallets.account(owner).getFrozenBalance().signum());
    }

    @Test
    void reconcileDetectsDifferencesOnBothSides() {
        UUID owner = user();
        var first = purchase(owner);
        first.setPaymentMethod("alipay");
        first.setEpayTradeNo("fixture-A");
        first.setPaidAt(LocalDateTime.now());
        first.setStatus(OrderStatus.PAID);
        orders.save(first);
        var second = purchase(owner);
        second.setPaymentMethod("alipay");
        second.setEpayTradeNo("fixture-B");
        second.setPaidAt(LocalDateTime.now());
        second.setStatus(OrderStatus.PAID);
        orders.save(second);
        var today = java.time.LocalDate.now();
        var statement =
                new WalletFinanceService.Statement(
                        today,
                        today,
                        "alipay",
                        java.util.List.of(
                                new WalletFinanceService.Entry(
                                        first.getId(), "fixture-A", new BigDecimal("80.00")),
                                new WalletFinanceService.Entry(
                                        UUID.randomUUID(), "fixture-C", new BigDecimal("20.00"))));
        var result = finance.reconcile(statement);
        var differences = (java.util.List<?>) result.get("differences");
        assertTrue(
                differences.stream()
                        .anyMatch(row -> ((Map<?, ?>) row).get("status").equals("STORE_ONLY")));
        assertTrue(
                differences.stream()
                        .anyMatch(row -> ((Map<?, ?>) row).get("status").equals("PLATFORM_ONLY")));
        assertTrue(
                differences.stream()
                        .anyMatch(
                                row -> ((Map<?, ?>) row).get("status").equals("AMOUNT_MISMATCH")));
    }

    Order purchase(UUID userId) {
        Order order = new Order();
        order.setUserId(userId);
        order.setOrderType(OrderType.DIRECT);
        order.setTotalAmount(new BigDecimal("70.00"));
        order.setActualAmount(order.getTotalAmount());
        order.setPaymentMethod("wallet");
        order.setExpiresAt(LocalDateTime.now().plusMinutes(15));
        orders.save(order);
        addLine(order, "CDK_DELIVERY");
        return order;
    }

    com.airecharge.entity.OrderItem addLine(Order order, String mode) {
        var line = new com.airecharge.entity.OrderItem();
        line.setOrderId(order.getId());
        line.setProductId(UUID.randomUUID());
        line.setProductTitle("Fixture");
        line.setQuantity(1);
        line.setUnitPrice(order.getActualAmount());
        line.setSubtotal(line.getUnitPrice());
        line.setFulfillmentMode(mode);
        return saleLines.save(line);
    }

    @Test
    void legacyReportsExcludeWalletRechargeAndUndeliveredBalanceSales() {
        UUID user = user();
        var day = java.time.LocalDate.of(2007, 11, 2);
        var top = purchase(user);
        top.setOrderType(OrderType.WALLET_RECHARGE);
        top.setPaymentMethod("alipay");
        var pending = purchase(user);
        var completed = purchase(user);
        var external = purchase(user);
        external.setPaymentMethod("wechat");
        for (var order : java.util.List.of(top, pending, completed, external)) {
            order.setPaidAt(day.atTime(12, 0));
            order.setStatus(
                    order == completed || order == top ? OrderStatus.DELIVERED : OrderStatus.PAID);
            orders.save(order);
        }
        assertThrows(BusinessException.class, () -> financeTrades.syncOrder(top.getId()));
        assertThrows(BusinessException.class, () -> financeTrades.syncOrder(pending.getId()));
        var selected = tradeRows.unsynced(org.springframework.data.domain.PageRequest.of(0, 100));
        assertTrue(selected.stream().anyMatch(o -> o.getId().equals(completed.getId())));
        assertFalse(selected.stream().anyMatch(o -> o.getId().equals(top.getId())));
        var filter =
                new com.airecharge.repository.WorkbenchQueryRepository.Filter(
                        day.atStartOfDay(), day.plusDays(1).atStartOfDay(), null, null, null, null);
        assertEquals(new BigDecimal("140.00"), workbench.totals(filter).salesAmount());
        var trend = dashboard.getSalesTrend("daily", day.toString(), day.toString());
        assertEquals(new BigDecimal("140.00"), ((Map<?, ?>) trend.getFirst()).get("sales_amount"));
    }

    @Test
    void mixedCartRefundRequiresAllItemsToBeCancellable() {
        UUID owner = user();
        settings.save(WalletConfigService.defaults().withEnabled(true), owner);
        wallets.adjust(
                owner, owner, "ADJUST", new BigDecimal("300.00"), "fixture", UUID.randomUUID());
        var mixed = purchase(owner);
        mixed.setOrderType(OrderType.CART);
        orders.save(mixed);
        var manual = addLine(mixed, "MANUAL_DELIVERY");
        payments.payFromWallet(mixed.getId(), owner);
        var task = new com.airecharge.recharge.RechargeTask();
        task.setOrderId(mixed.getId());
        task.setOrderItemId(manual.getId());
        task.setUnitNo(1);
        task.setMode("MANUAL_DELIVERY");
        task.setRequestKey(UUID.randomUUID().toString());
        task.setStatus("MANUAL_REVIEW");
        tasks.save(task);
        payments.refund(mixed.getId(), owner, "未开始的混合订单");
        payments.refund(mixed.getId(), owner, "未开始的混合订单");
        assertEquals("CLOSED", tasks.findById(task.getId()).orElseThrow().getStatus());

        var processing = purchase(owner);
        var line = addLine(processing, "AUTO_RECHARGE");
        payments.payFromWallet(processing.getId(), owner);
        var inFlight = new com.airecharge.recharge.RechargeTask();
        inFlight.setOrderId(processing.getId());
        inFlight.setOrderItemId(line.getId());
        inFlight.setUnitNo(1);
        inFlight.setMode("AUTO_RECHARGE");
        inFlight.setRequestKey(UUID.randomUUID().toString());
        inFlight.setStatus("VERIFYING");
        inFlight.setSubmissionStarted(true);
        tasks.save(inFlight);
        assertThrows(
                BusinessException.class, () -> payments.refund(processing.getId(), owner, "验证中"));
        var assigned = purchase(owner);
        payments.payFromWallet(assigned.getId(), owner);
        var key = new com.airecharge.entity.CardKey();
        key.setContent("TEST-ONLY-" + UUID.randomUUID());
        key.setProductId(UUID.randomUUID());
        key.setOrderId(assigned.getId());
        key.setStatus(com.airecharge.constant.CardKeyStatus.LOCKED);
        cards.save(key);
        assertThrows(
                BusinessException.class, () -> payments.refund(assigned.getId(), owner, "库存已锁定"));
        assertEquals(new BigDecimal("70.00"), wallets.account(owner).getTotalRefunded());
    }

    @Test
    void concurrentPurchasesCannotOverdrawAndRefundIsIdempotent() throws Exception {
        UUID owner = user(), admin = user();
        settings.save(WalletConfigService.defaults().withEnabled(true), admin);
        wallets.adjust(
                owner, admin, "ADJUST", new BigDecimal("100.00"), "fixture", UUID.randomUUID());
        UUID first = purchase(owner).getId(), second = purchase(owner).getId();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures =
                    java.util.List.of(first, second).stream()
                            .map(
                                    id ->
                                            pool.submit(
                                                    () -> {
                                                        start.await();
                                                        try {
                                                            payments.payFromWallet(id, owner);
                                                            return true;
                                                        } catch (BusinessException e) {
                                                            return false;
                                                        }
                                                    }))
                            .toList();
            start.countDown();
            assertNotEquals(
                    futures.get(0).get(15, TimeUnit.SECONDS),
                    futures.get(1).get(15, TimeUnit.SECONDS));
        }
        UUID paid =
                orders.findById(first).orElseThrow().getStatus() == OrderStatus.PAID
                        ? first
                        : second;
        payments.payFromWallet(paid, owner);
        assertEquals(new BigDecimal("30.00"), wallets.account(owner).getAvailableBalance());
        payments.refund(paid, admin, "取消未交付订单");
        payments.refund(paid, admin, "取消未交付订单");
        var summary = wallets.account(owner);
        assertEquals(new BigDecimal("100.00"), summary.getAvailableBalance());
        assertEquals(new BigDecimal("70.00"), summary.getTotalSpent());
        assertEquals(new BigDecimal("70.00"), summary.getTotalRefunded());
        assertEquals(3, wallets.transactions(owner, 1, 20).getPagination().getTotal());
    }
}
