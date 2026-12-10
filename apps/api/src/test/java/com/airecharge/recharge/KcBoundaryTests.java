package com.airecharge.recharge;

import com.airecharge.constant.CardKeyStatus;
import com.airecharge.constant.OrderStatus;
import com.airecharge.context.RequestContext;
import com.airecharge.entity.CardKey;
import com.airecharge.entity.Order;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.CardKeyRepository;
import com.airecharge.repository.OrderRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KcBoundaryTests {
    @Test void clientSignsExactRawBodyAndKeepsOneUnitIdentity(@TempDir Path dir) throws Exception {
        var mapper=new ObjectMapper().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        var keys=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path file=dir.resolve("signer.pem");
        Files.writeString(file,"-----BEGIN PRIVATE KEY-----\n"+Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded())+"\n-----END PRIVATE KEY-----\n");
        UUID unit=UUID.randomUUID();
        AtomicInteger verified=new AtomicInteger();
        var receipt = new AtomicReference<Map<String,Object>>(Map.of("clientOrder",unit.toString(),"status","pending"));
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/",x->{
            try {
                var headers=x.getRequestHeaders();
                byte[] body=x.getRequestBody().readAllBytes();
                String route=x.getRequestURI().getPath();
                String canonical=String.join("\n","KC-MIDDLEWARE-REQUEST-V1",headers.getFirst("X-KC-Principal"),
                    headers.getFirst("X-KC-Key-Id"),x.getRequestMethod(),route,headers.getFirst("X-KC-Timestamp"),
                    headers.getFirst("X-KC-Nonce"),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
                var sig=Signature.getInstance("Ed25519"); sig.initVerify(keys.getPublic()); sig.update(canonical.getBytes(StandardCharsets.UTF_8));
                if (!sig.verify(Base64.getUrlDecoder().decode(headers.getFirst("X-KC-Signature")))) throw new GeneralSecurityException();
                if (!route.endsWith("validate") && !unit.toString().equals(mapper.readTree(body).path("clientOrder").asText())) throw new GeneralSecurityException();
                verified.incrementAndGet();
                var response=route.endsWith("/validate")?Map.of("plan","plus"):receipt.get();
                byte[] bytes=mapper.writeValueAsBytes(response); x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);
            } catch(Exception e) {x.sendResponseHeaders(400,-1);} finally {x.close();}
        });
        server.start();
        try {
            var client=new KcClient(mapper,true,"http://127.0.0.1:"+server.getAddress().getPort(),"orion","s1",file.toString());
            assertEquals("pending",client.redeem("KC-"+"A".repeat(26),unit));
            assertEquals("pending",client.result(unit));
            assertEquals(3,verified.get());

            String time = "2026-12-10T03:00:00.000Z";
            String subscription = "SIM-SUB-ABCDEF0123456789";
            var prepared = Map.of("stage","payment_prepared","at",time);
            receipt.set(Map.of("clientOrder",unit.toString(),"status","pending","fulfillmentMode","test","progress",List.of(
                    Map.of("stage","payment_prepared","at",time,"internalReference","private"),
                    prepared, Map.of("stage","payment_succeeded","at","bad-date"),
                    Map.of("stage","subscription_confirmed","at",time), Map.of("stage","internal_detail","at",time))));
            assertEquals(mapper.valueToTree(Map.of("status","pending","fulfillmentMode","test","progress",List.of(prepared))),
                    mapper.valueToTree(client.receipt(unit)));
            receipt.set(Map.of("clientOrder",unit.toString(),"status","failed","progress",List.of(
                    Map.of("stage","payment_succeeded","at",time),Map.of("stage","payment_failed","at",time))));
            assertEquals(mapper.valueToTree(Map.of("status","failed")),mapper.valueToTree(client.receipt(unit)));
            receipt.set(Map.of("clientOrder",unit.toString(),"status","fulfilled","finishedAt",time,
                    "fulfillmentMode","test","testSubscriptionOrder",subscription,"privateEvidence","should not leave the server"));
            var expected = Map.of("status","fulfilled","finishedAt",time,"fulfillmentMode","test","testSubscriptionOrder",subscription);
            assertEquals(mapper.valueToTree(expected),mapper.valueToTree(client.receipt(unit)));
            receipt.set(Map.of("clientOrder",unit.toString(),"status","failed","finishedAt",time,
                    "fulfillmentMode","test","testSubscriptionOrder",subscription));
            assertEquals(mapper.valueToTree(Map.of("status","failed","finishedAt",time,"fulfillmentMode","test","testSubscriptionOrder",subscription)),
                    mapper.valueToTree(client.receipt(unit)));
            for (var invalid : List.of("live-order-id",subscription+"\n",42)) {
                receipt.set(Map.of("clientOrder",unit.toString(),"status","fulfilled","fulfillmentMode","test","testSubscriptionOrder",invalid));
                assertNull(client.receipt(unit).testSubscriptionOrder());
            }
            receipt.set(Map.of("clientOrder",unit.toString(),"status","fulfilled","testSubscriptionOrder",subscription));
            assertNull(client.receipt(unit).testSubscriptionOrder());
            receipt.set(Map.of("clientOrder",unit.toString(),"status","pending","fulfillmentMode","test","testSubscriptionOrder",subscription));
            assertEquals(mapper.valueToTree(Map.of("status","pending")),mapper.valueToTree(client.receipt(unit)));
            for (var other : List.of("pending","failed","authorization_expired")) {
                receipt.set(Map.of("clientOrder",unit.toString(),"status",other,"finishedAt",time,"fulfillmentMode","test"));
                assertEquals(mapper.valueToTree(Map.of("status",other)), mapper.valueToTree(client.receipt(unit)));
            }
            receipt.set(Map.of("clientOrder",unit.toString(),"status","fulfilled"));
            assertEquals(mapper.valueToTree(Map.of("status","fulfilled")),mapper.valueToTree(client.receipt(unit)));
            for (var invalid : List.of("2026-12-32T00:00:00Z","2026-12-10T08:00:00+08:00","unknown",42)) {
                receipt.set(Map.of("clientOrder",unit.toString(),"status","fulfilled","finishedAt",invalid,"fulfillmentMode","live"));
                assertEquals(mapper.valueToTree(Map.of("status","fulfilled")),mapper.valueToTree(client.receipt(unit)));
            }
            receipt.set(Map.of("clientOrder",UUID.randomUUID().toString(),"status","fulfilled","finishedAt",time));
            assertThrows(BusinessException.class,()->client.receipt(unit));
        } finally {server.stop(0);}
    }

    @Test void responseDeadlineIncludesTheBodyAndTheLimitCoversChunkedData() throws Exception {
        var bodyStarted = new CountDownLatch(1);
        var releaseBody = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/slow", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                var body = exchange.getResponseBody();
                body.write('{');
                body.flush();
                bodyStarted.countDown();
                try { releaseBody.await(10, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
        });
        server.createContext("/large", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write(new byte[4097]);
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var large = HttpRequest.newBuilder(base.resolve("/large")).timeout(Duration.ofSeconds(2)).build();
            assertThrows(ExecutionException.class, () -> KcClient.sendBounded(http, large));
            var slow = HttpRequest.newBuilder(base.resolve("/slow")).timeout(Duration.ofSeconds(1)).build();
            assertTimeoutPreemptively(Duration.ofSeconds(4), () -> {
                try {
                    KcClient.sendBounded(http, slow);
                    fail("A partial response must not complete");
                } catch (ExecutionException e) {
                    assertInstanceOf(HttpTimeoutException.class, e.getCause());
                } catch (TimeoutException expected) { /* The full response missed its deadline. */ }
            });
            assertEquals(0, bodyStarted.getCount());
        } finally {
            releaseBody.countDown();
            server.stop(0);
        }
    }

    @Test void onlyOwnerOfDeliveredSoldCodeCanSubmit() {
        var orders=mock(OrderRepository.class); var cards=mock(CardKeyRepository.class); var client=mock(KcClient.class);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var receipts = mock(com.airecharge.service.GuestReceiptService.class);
        var controller=new KcOrderController(orders,cards,client,new com.airecharge.service.OrderAccess(orders, request, receipts));
        UUID owner=UUID.randomUUID(),orderId=UUID.randomUUID();
        var order=new Order(); order.setUserId(owner); order.setStatus(OrderStatus.DELIVERED);
        var key=new CardKey(); key.setId(UUID.randomUUID()); key.setStatus(CardKeyStatus.SOLD);key.setContent("KC-"+"A".repeat(26));
        var input=new KcOrderController.Code(key.getContent());
        when(orders.findById(orderId)).thenReturn(Optional.of(order));
        try {
            RequestContext.set(new RequestContext.UserInfo(UUID.randomUUID(),"other","USER"));
            assertThrows(BusinessException.class,()->controller.redeem(orderId,input));
            verifyNoInteractions(cards,client);
            RequestContext.set(new RequestContext.UserInfo(owner,"buyer","USER"));
            order.setStatus(OrderStatus.REFUNDED);
            assertThrows(BusinessException.class,()->controller.redeem(orderId,input));
            order.setStatus(OrderStatus.DELIVERED);
            when(cards.deliveredCustomerKeys(orderId)).thenReturn(List.of());
            assertThrows(BusinessException.class,()->controller.redeem(orderId,input));
            when(cards.deliveredCustomerKeys(orderId)).thenReturn(List.of(key));
            assertThrows(BusinessException.class,()->controller.redeem(orderId,new KcOrderController.Code("KC-"+"B".repeat(26))));
            when(client.redeem(key.getContent(),key.getId())).thenReturn("pending");
            controller.redeem(orderId,input);
            verify(client).redeem(key.getContent(),key.getId());
            RequestContext.clear();
            order.setUserId(null);
            assertThrows(BusinessException.class,()->controller.result(orderId,input));
            order.setSessionToken("local-visitor");
            request.addHeader("X-Session-Token","other-visitor");
            assertThrows(BusinessException.class,()->controller.result(orderId,input));
            request.removeHeader("X-Session-Token");
            request.addHeader("X-Session-Token","local-visitor");
            var current = new KcClient.RedemptionResult("pending",null,null,null,null);
            when(client.receipt(key.getId())).thenReturn(current);
            assertEquals(current,controller.result(orderId,input).getData());
            request.addHeader("X-Order-Receipt","wrong-receipt");
            assertThrows(BusinessException.class,()->controller.result(orderId,input));
            request.removeHeader("X-Order-Receipt");
            request.addHeader("X-Order-Receipt","valid-receipt");
            when(receipts.matches(order,"valid-receipt")).thenReturn(true);
            controller.result(orderId,input);
        } finally {RequestContext.clear();}
    }
}
