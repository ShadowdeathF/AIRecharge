package com.airecharge.invoice;

import com.airecharge.constant.OrderStatus;
import com.airecharge.constant.OrderType;
import com.airecharge.entity.Order;
import com.airecharge.entity.User;
import com.airecharge.exception.BusinessException;
import com.airecharge.repository.OrderRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.recharge.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import com.airecharge.utils.JwtUtils;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InvoiceIntegrationTests {
    @Autowired InvoiceService service;
    @Autowired OrderRepository orders;
    @Autowired UserRepository users;
    @Autowired MockMvc mvc;
    @Autowired JwtUtils jwt;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @MockBean NotificationService notifications;
    final Map<String,Object> details = Map.of("title","企业","tax_id","913100000000000001","email","buyer@example.test");

    @Test void authenticatedFormsIssueAndDownloadTheSamePdfAndExportTheIssuedAmount() throws Exception {
        Order order=paid("alipay");
        Order adminOrder=paid("alipay");
        var admin=users.findById(adminOrder.getUserId()).orElseThrow();
        admin.setRole(com.airecharge.constant.UserRole.ADMIN);
        String buyer="Bearer "+jwt.generateToken(order.getUserId(),"buyer","USER");
        String staff="Bearer "+jwt.generateToken(admin.getId(),admin.getUsername(),"ADMIN");
        String request=json.writeValueAsString(Map.of("order_id",order.getId(),"invoice_type","NORMAL","details",details));
        var application=mvc.perform(post("/user/invoices").header("Authorization",buyer).contentType("application/json").content(request))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        String id=json.readTree(application).path("data").path("id").asText();
        mvc.perform(post("/admin/invoices/"+id+"/approve").header("Authorization",staff)).andExpect(status().isOk());
        byte[] content="%PDF-1.7\nInvoice\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        mvc.perform(multipart("/admin/invoices/"+id+"/issue").file(new MockMultipartFile("file","test.pdf","application/pdf",content))
                .param("invoice_number","UI0001").param("issued_amount","89.50").header("Authorization",staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("ISSUED"));
        mvc.perform(get("/user/invoices/"+id+"/file").header("Authorization",buyer))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control",org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(content().bytes(content));
        mvc.perform(get("/admin/invoices/export").param("status","ISSUED").header("Authorization",staff))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("\"89.50\",\"UI0001\"")));
    }

    @Test void adminEndpointsRejectCustomersAndPrivateRecordsStayWithTheirOwner() throws Exception {
        Order order=paid("alipay");
        var row=service.apply(order.getUserId(),order.getId(),"NORMAL",details);
        String stranger="Bearer " + jwt.generateToken(com.airecharge.TestCustomer.save(users).getId(),"other","USER");
        mvc.perform(get("/user/invoices")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/invoices/export").header("Authorization",stranger)).andExpect(status().isForbidden());
        mvc.perform(get("/user/invoices").header("Authorization",stranger)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.list").isEmpty());
        mvc.perform(get("/user/invoices/"+row.getId()+"/file").header("Authorization",stranger)).andExpect(status().isNotFound());
        var profile=service.saveProfile(order.getUserId(),null,"NORMAL",details);
        assertThrows(BusinessException.class,()->service.removeProfile(UUID.randomUUID(),profile.getId()));
        assertEquals(1,service.profiles(order.getUserId()).size());
    }

    @Test
    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    void racingApplicationsShareOneTransactionSource() throws Exception {
        Order order=paid("alipay");
        var start=new CountDownLatch(1);
        Callable<Boolean> apply=()->{
            start.await();
            try { service.apply(order.getUserId(),order.getId(),"NORMAL",details); return true; }
            catch (BusinessException alreadyApplied) { return false; }
        };
        var executor=Executors.newFixedThreadPool(2);
        try {
            var first=executor.submit(apply);
            var second=executor.submit(apply);
            start.countDown();
            assertNotEquals(first.get(10,TimeUnit.SECONDS),second.get(10,TimeUnit.SECONDS));
            assertEquals(1,service.list(order.getUserId(),null,1).getPagination().getTotal());
        } finally { executor.shutdownNow(); }
    }

    private Order paid(String method) {
        var user = new User();
        user.setUsername("invoice-" + UUID.randomUUID());
        user.setEmail(UUID.randomUUID() + "@example.test");
        user.setPasswordHash("test");
        users.save(user);
        var order = new Order();
        order.setUserId(user.getId());
        order.setOrderType(OrderType.DIRECT);
        order.setActualAmount(new BigDecimal("105.00"));
        order.setPaidAt(LocalDateTime.now());
        order.setStatus(OrderStatus.PAID);
        order.setPaymentMethod(method);
        return orders.saveAndFlush(order);
    }

    @Test void issuanceRequiresApprovalPrivateFileAndOwnedPaidOrder() {
        Order order = paid("alipay");
        UUID user = order.getUserId(), admin = UUID.randomUUID(), stranger = UUID.randomUUID();
        assertThrows(BusinessException.class, () -> service.apply(stranger, order.getId(), "NORMAL", details));
        var application = service.apply(user, order.getId(), "NORMAL", details);
        UUID id = application.getId();
        assertThrows(BusinessException.class, () -> service.apply(user, order.getId(), "NORMAL", details));
        var pdf = new MockMultipartFile("file","invoice.pdf","application/pdf","%PDF-1.7\nInvoice\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        assertThrows(BusinessException.class, () -> service.issue(id,admin,"1234",new BigDecimal("105"),pdf));
        service.review(id,admin,true,null);
        var invalid = new MockMultipartFile("file","invoice.pdf","application/pdf","html".getBytes());
        assertThrows(BusinessException.class, () -> service.issue(id,admin,"1234",new BigDecimal("105"),invalid));
        assertThrows(BusinessException.class, () -> service.issue(id,admin,"1234",new BigDecimal("106"),pdf));
        service.issue(id,admin,"1234",new BigDecimal("100"),pdf);
        assertArrayEquals("%PDF-1.7\nInvoice\n%%EOF".getBytes(StandardCharsets.US_ASCII),service.file(id,user));
        assertThrows(BusinessException.class, () -> service.file(id,stranger));
        assertThrows(BusinessException.class, () -> service.issue(id,admin,"1235",new BigDecimal("100"),pdf));
        verify(notifications,times(1)).enqueue(eq("invoice-issued:"+id),eq("buyer@example.test"),anyString(),anyString());
    }

    @Test void rechargeSnapshotsAndOneInvoicePerTransaction() {
        Order order = paid("alipay");
        order.setOrderType(OrderType.WALLET_RECHARGE);
        for (int i=0;i<2;i++) service.createForTopUp(order.getUserId(),order.getId(),"NORMAL",details,
                new BigDecimal("105.00"),new BigDecimal("5.00"));
        var rows = service.list(order.getUserId(),null,1);
        assertEquals(1,rows.getList().size());
        assertEquals(new BigDecimal("5.00"),rows.getList().getFirst().getSurcharge());
        assertThrows(BusinessException.class, () -> service.apply(order.getUserId(), order.getId(),"NORMAL",details));
        Order consumption = paid("wallet");
        assertThrows(BusinessException.class, () -> service.apply(consumption.getUserId(),consumption.getId(),"NORMAL",details));
    }

    @Test void correctionPreservesSourceAndDoesNotAllowDuplicateIssue() {
        Order order=paid("alipay");
        var original=service.apply(order.getUserId(),order.getId(),"NORMAL",details);
        assertThrows(BusinessException.class, () -> service.review(original.getId(),UUID.randomUUID(),false," "));
        service.review(original.getId(),UUID.randomUUID(),false,"请核对抬头");
        assertThrows(BusinessException.class, () -> service.correct(original.getId(),UUID.randomUUID(),details));
        service.correct(original.getId(),order.getUserId(),details);
        assertEquals("PENDING",original.getStatus().name());
        service.cancel(original.getId(),order.getUserId());
        assertEquals("CANCELLED",original.getStatus().name());
        assertThrows(BusinessException.class, () -> service.validateDetails("SPECIAL",details));
        assertThrows(BusinessException.class, () -> service.validateDetails("NORMAL",Map.of("title","企业","email","x\ny")));
    }
}
