package com.orionkey.wallet;

import com.orionkey.constant.OrderStatus;
import com.orionkey.constant.OrderType;
import com.orionkey.entity.Order;
import com.orionkey.entity.User;
import com.orionkey.exception.BusinessException;
import com.orionkey.repository.OrderRepository;
import com.orionkey.repository.UserRepository;
import com.orionkey.service.MockPaymentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "payment.mock-enabled=true")
class WalletIntegrationTests {
    @Autowired WalletService wallets;
    @Autowired WalletRechargeService recharges;
    @Autowired WalletConfigService settings;
    @Autowired PaidOrderService payments;
    @Autowired MockPaymentService mock;
    @Autowired com.orionkey.invoice.InvoiceService invoices;
    @Autowired WalletFinanceService finance;
    @Autowired com.orionkey.service.OrderService checkout;
    @Autowired com.orionkey.repository.ProductRepository products;
    @Autowired com.orionkey.repository.CardKeyRepository cards;
    @Autowired UserRepository users;
    @Autowired OrderRepository orders;

    UUID user() {
        User user = new User();
        user.setUsername("w" + UUID.randomUUID().toString().substring(0,16));
        user.setEmail(user.getUsername() + "@example.test");
        user.setPasswordHash("test");
        return users.save(user).getId();
    }

    @Test void quotesAreExactAndRejectFractionalCents() {
        var config = WalletConfigService.defaults();
        assertEquals(new BigDecimal("0.00"), config.surcharge(new BigDecimal("1000"), "NONE"));
        assertEquals(new BigDecimal("50.00"), config.surcharge(new BigDecimal("1000"), "NORMAL"));
        assertEquals(new BigDecimal("100.00"), config.surcharge(new BigDecimal("1000"), "SPECIAL"));
        assertThrows(BusinessException.class, () -> config.surcharge(new BigDecimal("100.001"), "NONE"));
    }

    @Test void topUpCreditsPrincipalOnceAndRequiresOwner() {
        UUID owner = user();
        var config = WalletConfigService.defaults();
        settings.save(config.withEnabled(true), owner);
        var input = new WalletRechargeService.Input(new BigDecimal("100.00"), "NONE", Map.of(), "mock", UUID.randomUUID().toString(), null);
        var result = recharges.create(owner, input, "127.0.0.1");
        UUID orderId = (UUID)((Map<?,?>)result.get("order")).get("id");
        assertEquals(orderId, ((Map<?,?>)recharges.create(owner, input, "127.0.0.1").get("order")).get("id"));
        assertThrows(BusinessException.class, () -> mock.complete(orderId, user(), null));
        mock.complete(orderId, owner, null);
        mock.complete(orderId, owner, null);
        assertEquals(new BigDecimal("100.00"), wallets.account(owner).getAvailableBalance());
        assertEquals(1, wallets.transactions(owner, 1, 20).getPagination().getTotal());
    }

    @Test void specialInvoiceKeepsItsQuotedPriceAcrossConfigurationChanges() {
        UUID owner=user();
        var initial=WalletConfigService.defaults().withEnabled(true);
        settings.save(initial,owner);
        var details=Map.<String,Object>of("title","Fixture Inc","email","invoice@example.test","tax_id","123456789012345678",
                "address","Test Street","phone","00000000","bank_name","Test Bank","bank_account","00000");
        var input=new WalletRechargeService.Input(new BigDecimal("1000.00"),"SPECIAL",details,"mock",UUID.randomUUID().toString(),null);
        var result=recharges.create(owner,input,"127.0.0.1");
        UUID order=(UUID)((Map<?,?>)result.get("order")).get("id");
        settings.save(new WalletConfigService.Config(false,initial.minAmount(),initial.maxAmount(),initial.quickAmounts(),BigDecimal.ZERO,BigDecimal.ZERO),owner);
        mock.complete(order,owner,null);
        mock.complete(order,owner,null);
        assertEquals(new BigDecimal("1000.00"),wallets.account(owner).getAvailableBalance());
        var applications=invoices.list(owner,null,1);
        assertEquals(1,applications.getList().size());
        assertEquals(new BigDecimal("1100.00"),applications.getList().getFirst().getRequestedAmount());
        assertEquals(new BigDecimal("100.00"),applications.getList().getFirst().getSurcharge());
    }

    @Test void checkoutReturnsThePaidOrderAndReplaysWithoutChargingAgain() {
        UUID owner=user();
        settings.save(WalletConfigService.defaults().withEnabled(true),owner);
        wallets.adjust(owner,owner,"ADJUST",new BigDecimal("100"),"期初余额",UUID.randomUUID());
        var product=new com.orionkey.entity.Product();
        product.setTitle("Fixture");product.setCategoryId(UUID.randomUUID());product.setBasePrice(new BigDecimal("75.00"));products.save(product);
        var card=new com.orionkey.entity.CardKey();
        card.setProductId(product.getId());card.setContent("TEST-ONLY-"+UUID.randomUUID());cards.save(card);
        var request=Map.<String,Object>of("product_id",product.getId().toString(),"quantity",1,"email","fixture@example.test",
                "payment_method","wallet","expected_total","75.00","idempotency_key",UUID.randomUUID().toString());
        var result=checkout.createDirectOrder(request,owner,"127.0.0.1",null);
        assertEquals("PAID",((Map<?,?>)result.get("order")).get("status"));
        assertEquals(((Map<?,?>)result.get("order")).get("id"),
                ((Map<?,?>)checkout.createDirectOrder(request,owner,"127.0.0.1",null).get("order")).get("id"));
        assertEquals(new BigDecimal("25.00"),wallets.account(owner).getAvailableBalance());
        var today=java.time.LocalDate.now();
        var totals=finance.summary(new WalletFinanceService.Filter(today,today,owner,null,null,null));
        assertEquals(0,((BigDecimal)totals.get("actual_receipts")).signum());
        assertEquals(0,((BigDecimal)totals.get("sales_revenue")).signum());
        assertEquals(new BigDecimal("75.00"),totals.get("consumed_amount"));
    }

    @Test void freezesAndAdjustmentsRequireAReasonAndPersistOneEntryPerRequest() {
        UUID owner=user(), request=UUID.randomUUID();
        wallets.adjust(owner,owner,"ADJUST",new BigDecimal("80.00"),"测试调整",request);
        wallets.adjust(owner,owner,"ADJUST",new BigDecimal("80.00"),"测试调整",request);
        assertThrows(BusinessException.class,()->wallets.adjust(owner,owner,"ADJUST",new BigDecimal("90.00"),"测试调整",request));
        wallets.adjust(owner,owner,"FREEZE",new BigDecimal("30.00"),"售后核实",UUID.randomUUID());
        assertEquals(new BigDecimal("50.00"),wallets.account(owner).getAvailableBalance());
        assertThrows(BusinessException.class,()->wallets.adjust(owner,owner,"UNFREEZE",new BigDecimal("50.00"),"解除",UUID.randomUUID()));
        wallets.adjust(owner,owner,"UNFREEZE",new BigDecimal("30.00"),"解除",UUID.randomUUID());
        assertEquals(new BigDecimal("80.00"),wallets.account(owner).getAvailableBalance());
        assertEquals(0,wallets.account(owner).getFrozenBalance().signum());
    }

    @Test void reconcileDetectsDifferencesOnBothSides() {
        UUID owner=user();
        var first=purchase(owner);
        first.setPaymentMethod("alipay");first.setEpayTradeNo("fixture-A");first.setPaidAt(LocalDateTime.now());first.setStatus(OrderStatus.PAID);orders.save(first);
        var second=purchase(owner);
        second.setPaymentMethod("alipay");second.setEpayTradeNo("fixture-B");second.setPaidAt(LocalDateTime.now());second.setStatus(OrderStatus.PAID);orders.save(second);
        var today=java.time.LocalDate.now();
        var statement=new WalletFinanceService.Statement(today,today,"alipay",java.util.List.of(
                new WalletFinanceService.Entry(first.getId(),"fixture-A",new BigDecimal("80.00")),
                new WalletFinanceService.Entry(UUID.randomUUID(),"fixture-C",new BigDecimal("20.00"))));
        var result=finance.reconcile(statement);
        var differences=(java.util.List<?>)result.get("differences");
        assertTrue(differences.stream().anyMatch(row->((Map<?,?>)row).get("status").equals("STORE_ONLY")));
        assertTrue(differences.stream().anyMatch(row->((Map<?,?>)row).get("status").equals("PLATFORM_ONLY")));
        assertTrue(differences.stream().anyMatch(row->((Map<?,?>)row).get("status").equals("AMOUNT_MISMATCH")));
    }

    Order purchase(UUID userId) {
        Order order = new Order();
        order.setUserId(userId);
        order.setOrderType(OrderType.DIRECT);
        order.setTotalAmount(new BigDecimal("70.00"));
        order.setActualAmount(order.getTotalAmount());
        order.setPaymentMethod("wallet");
        order.setExpiresAt(LocalDateTime.now().plusMinutes(15));
        return orders.save(order);
    }

    @Test void concurrentPurchasesCannotOverdrawAndRefundIsIdempotent() throws Exception {
        UUID owner = user(), admin = user();
        settings.save(WalletConfigService.defaults().withEnabled(true), admin);
        wallets.adjust(owner, admin, "ADJUST", new BigDecimal("100.00"), "fixture", UUID.randomUUID());
        UUID first = purchase(owner).getId(), second = purchase(owner).getId();
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = java.util.List.of(first, second).stream().map(id -> pool.submit(() -> {
                start.await();
                try { payments.payFromWallet(id, owner); return true; }
                catch (BusinessException e) { return false; }
            })).toList();
            start.countDown();
            assertNotEquals(futures.get(0).get(15, TimeUnit.SECONDS), futures.get(1).get(15, TimeUnit.SECONDS));
        }
        UUID paid = orders.findById(first).orElseThrow().getStatus() == OrderStatus.PAID ? first : second;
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
