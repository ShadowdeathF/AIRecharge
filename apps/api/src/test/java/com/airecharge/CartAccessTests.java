package com.airecharge;

import com.airecharge.entity.CartItem;
import com.airecharge.entity.CardKey;
import com.airecharge.entity.Product;
import com.airecharge.repository.CartItemRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.utils.JwtUtils;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CartAccessTests {
    @Autowired MockMvc mvc;
    @Autowired CartItemRepository items;
    @Autowired UserRepository users;
    @Autowired JwtUtils jwt;
    @Autowired EntityManager em;

    @Test void blankGuestSessionHasAnEmptyCart() throws Exception {
        row(null, " ");
        mvc.perform(get("/cart").header("X-Session-Token", " ")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test void rowsOwnedByAccountsAreExcludedFromGuestReadsAndMerges() throws Exception {
        var owner = TestCustomer.save(users);
        var other = TestCustomer.save(users);
        String session = UUID.randomUUID().toString();
        var item = row(owner.getId(), session);
        mvc.perform(get("/cart").header("X-Session-Token", session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        mvc.perform(get("/cart").header("X-Session-Token", session)
                        .header("Authorization", "Bearer " + jwt.generateToken(other.getId(), other.getUsername(), "USER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
        assertThat(items.findById(item.getId()).orElseThrow().getUserId()).isEqualTo(owner.getId());
    }

    @Test void addingWithABlankGuestSessionIssuesAnIsolatedCart() throws Exception {
        var product = new Product();
        product.setTitle("Guest cart fixture");
        product.setCategoryId(UUID.randomUUID());
        product.setBasePrice(BigDecimal.ONE);
        em.persist(product);
        var card = new CardKey();
        card.setProductId(product.getId());
        card.setContent("fixture-" + UUID.randomUUID());
        em.persist(card);
        String session = mvc.perform(post("/cart/items").header("X-Session-Token", " ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"product_id\":\"" + product.getId() + "\",\"quantity\":1}"))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("X-Session-Token");
        assertThat(session).isNotBlank();
        mvc.perform(get("/cart").header("X-Session-Token", session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].product_id").value(product.getId().toString()));
        mvc.perform(get("/cart")).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty());
    }

    @Test void aGuestSessionCannotDeleteAnAccountCartRow() throws Exception {
        var owner = TestCustomer.save(users);
        String session = UUID.randomUUID().toString();
        var item = row(owner.getId(), session);
        mvc.perform(delete("/cart/items/{id}", item.getId()).header("X-Session-Token", session))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(com.airecharge.constant.ErrorCode.FORBIDDEN));
        mvc.perform(delete("/cart/items/{id}", item.getId())
                        .header("Authorization", "Bearer " + jwt.generateToken(owner.getId(), owner.getUsername(), "USER")))
                .andExpect(status().isOk());
    }

    private CartItem row(UUID owner, String session) {
        var item = new CartItem();
        item.setUserId(owner);
        item.setSessionToken(session);
        item.setProductId(UUID.randomUUID());
        item.setQuantity(1);
        return items.saveAndFlush(item);
    }
}
