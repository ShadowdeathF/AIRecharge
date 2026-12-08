package com.airecharge;

import com.airecharge.constant.UserRole;
import com.airecharge.repository.OperationLogRepository;
import com.airecharge.repository.UserRepository;
import com.airecharge.repository.VisitStatsRepository;
import com.airecharge.utils.JwtUtils;
import org.apache.catalina.Globals;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "rate-limit.trusted-proxies=192.0.2.20,192.0.2.21")
@AutoConfigureMockMvc
@Transactional
class RequestSourceTests {
    @Autowired MockMvc mvc;
    @Autowired VisitStatsRepository visits;
    @Autowired OperationLogRepository logs;
    @Autowired UserRepository users;
    @Autowired JwtUtils jwt;

    @Test void directVisitsAreGroupedByConnectionAddress() throws Exception {
        for (String header : new String[]{"198.51.100.31", "198.51.100.32"}) {
            mvc.perform(post("/visit/track").with(peer("192.0.2.30"))
                    .header("X-Forwarded-For", header).header("X-Real-IP", header))
                    .andExpect(status().isNoContent());
        }
        assertThat(visits.findByVisitDate(LocalDate.now()).orElseThrow().getUv()).isOne();
    }

    @Test void auditUsesTheNearestUntrustedHopBehindConfiguredProxies() throws Exception {
        var admin = TestCustomer.save(users);
        admin.setRole(UserRole.ADMIN);
        users.saveAndFlush(admin);
        mvc.perform(post("/admin/categories").with(peer("192.0.2.20"))
                .header("X-Forwarded-For", "198.51.100.40, 198.51.100.41, 192.0.2.21")
                .header("Authorization", "Bearer " + jwt.generateToken(admin.getId(), admin.getUsername(), "ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"source-fixture\"}"))
                .andExpect(status().isOk());
        assertThat(logs.findAll()).filteredOn(log -> admin.getId().equals(log.getUserId()))
                .singleElement().satisfies(log -> assertThat(log.getIpAddress()).isEqualTo("198.51.100.41"));
    }

    @Test void trustedSingleHopProxyCanSupplyRealIpAndProtocol() throws Exception {
        mvc.perform(post("/visit/track").with(peer("192.0.2.20")).header("X-Real-IP", "198.51.100.51")
                        .header("X-Forwarded-Proto", "https"))
                .andExpect(status().isNoContent())
                .andExpect(request().attribute(Globals.REMOTE_IP_FILTER_SECURE, true));
        mvc.perform(post("/visit/track").with(peer("192.0.2.20")).header("X-Real-IP", "198.51.100.52")
                        .header("X-Forwarded-For", "198.51.100.51"))
                .andExpect(status().isNoContent());
        assertThat(visits.findByVisitDate(LocalDate.now()).orElseThrow().getUv()).isEqualTo(2);
    }

    private RequestPostProcessor peer(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }
}
