package com.airecharge;

import com.airecharge.entity.PaymentChannel;
import com.airecharge.entity.User;
import com.airecharge.repository.*;
import com.airecharge.service.EpayService;
import com.airecharge.service.WebhookService;
import com.airecharge.wallet.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest(properties="spring.datasource.url=jdbc:h2:mem:epay_wallet;MODE=PostgreSQL")
@Transactional
class EpayWalletIntegrationTests {
    @Autowired RestTemplate http;
    @Autowired EpayService epay;
    @Autowired WebhookService callbacks;
    @Autowired PaymentChannelRepository channels;
    @Autowired UserRepository users;
    @Autowired WalletConfigService rules;
    @Autowired WalletRechargeService topups;
    @Autowired WalletService wallets;

    @Test void onlyMatchedServerPaymentCreditsPrincipalAndKeepsOneEntry() {
        var customer = new User();
        customer.setUsername("epay-fixture");
        customer.setEmail("epay@example.invalid");
        customer.setPasswordHash("fixture");
        UUID owner = users.save(customer).getId();
        var channel = new PaymentChannel();
        channel.setChannelCode("alipay");
        channel.setChannelName("Test");
        channel.setConfigData("""
                {"pid":"fixture","key":"test-only","api_url":"https://gateway.invalid/",
                 "notify_url":"https://store.invalid/callback","return_url":"https://store.invalid/order/query"}
                """);
        channels.save(channel);
        rules.save(new WalletConfigService.Config(true,BigDecimal.ONE,new BigDecimal("10000"),List.of(BigDecimal.TEN),
                new BigDecimal("0.05"),new BigDecimal("0.10")),owner);
        var previousFactory = http.getRequestFactory();
        try {
            var mock = MockRestServiceServer.bindTo(http).build();
            mock.expect(requestTo("https://gateway.invalid/mapi.php")).andRespond(withSuccess(
                    "{\"code\":1,\"trade_no\":\"test-trade\",\"payurl\":\"https://gateway.invalid/test\"}",MediaType.APPLICATION_JSON));
            var charge = topups.create(owner,new WalletRechargeService.Input(new BigDecimal("100"),"NORMAL",
                    Map.of("title","测试抬头","email","epay@example.invalid"),"alipay",UUID.randomUUID().toString(),"pc"),"127.0.0.1");
            String id = charge.get("order_id").toString();
            assertEquals(0,wallets.account(owner).getAvailableBalance().signum());
            mock.verify();
            mock.reset();
            Map<String,String> params = new HashMap<>(Map.of("pid","fixture","type","alipay","out_trade_no",id,
                    "trade_no","test-trade","trade_status","TRADE_SUCCESS","money","105.00"));
            params.put("sign","invalid");
            assertEquals("FAIL",callbacks.processEpayCallback(params));
            params.put("sign",epay.buildSign("test-only",params));
            mock.expect(requestTo("https://gateway.invalid/api.php?act=order&pid=fixture&key=test-only&out_trade_no="+id))
                    .andRespond(withSuccess("{\"code\":1,\"status\":1,\"money\":\"105.00\",\"pid\":\"fixture\",\"trade_no\":\"test-trade\",\"out_trade_no\":\""+id+"\"}",MediaType.APPLICATION_JSON));
            assertEquals("SUCCESS",callbacks.processEpayCallback(params));
            assertEquals("SUCCESS",callbacks.processEpayCallback(params));
            mock.verify();
            assertEquals(0,new BigDecimal("100.00").compareTo(wallets.account(owner).getAvailableBalance()));
        } finally {
            http.setRequestFactory(previousFactory);
        }
    }
}
