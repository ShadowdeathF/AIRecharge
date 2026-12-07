package com.orionkey;

import com.orionkey.constant.OrderType;
import com.orionkey.entity.Order;
import com.orionkey.repository.OrderRepository;
import com.orionkey.utils.JwtUtils;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest @AutoConfigureMockMvc @Transactional
class OrderReceiptAccessTests {
    @Autowired MockMvc mvc;
    @Autowired OrderRepository orders;
    @Autowired JwtUtils jwt;

    @Test void emailSearchAndEveryReceiptOperationRespectOwnership() throws Exception {
        UUID owner = UUID.randomUUID();
        Order order = new Order();
        order.setUserId(owner);
        order.setEmail("receipt@example.invalid");
        order.setOrderType(OrderType.DIRECT);
        order.setActualAmount(BigDecimal.TEN);
        order.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        order.setPaymentMethod("mock");
        orders.saveAndFlush(order);
        String other = "Bearer " + jwt.generateToken(UUID.randomUUID(),"other","USER");
        String url = "/orders/"+order.getId();
        String byId = "{\"order_ids\":[\""+order.getId()+"\"]}";
        for (var request : java.util.List.of(get(url+"/status"), get(url+"/export"),post(url+"/repay"),post(url+"/refresh"),
                post("/orders/query").contentType(MediaType.APPLICATION_JSON).content("{\"emails\":[\"receipt@example.invalid\"]}"),
                post("/orders/deliver").contentType(MediaType.APPLICATION_JSON).content(byId))) {
            mvc.perform(request.header("Authorization",other)).andExpect(status().is4xxClientError());
        }
        mvc.perform(post("/orders/query").header("Authorization","Bearer "+jwt.generateToken(owner,"owner","USER"))
                        .contentType(MediaType.APPLICATION_JSON).content(byId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(order.getId().toString()));
    }
}
