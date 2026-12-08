package com.airecharge.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.filters.RemoteIpFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Resolve the connection's forwarding information before security, logging and controllers use it. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class TrustedProxyFilter implements Filter {
    private final RemoteIpFilter forwardedFor;
    private final RemoteIpFilter realIp;

    public TrustedProxyFilter(@Value("${rate-limit.trusted-proxies:127.0.0.1,::1,0:0:0:0:0:0:0:1}") String proxies) {
        String trusted = Arrays.stream(proxies.split(",")).map(String::trim)
                .filter(address -> !address.isEmpty()).map(Pattern::quote).collect(Collectors.joining("|"));
        forwardedFor = configure(trusted, "X-Forwarded-For");
        realIp = configure(trusted, "X-Real-IP");
    }

    private RemoteIpFilter configure(String trusted, String header) {
        var filter = new RemoteIpFilter();
        filter.setInternalProxies(trusted);
        filter.setRemoteIpHeader(header);
        filter.setHostHeader("X-Forwarded-Host");
        filter.setPortHeader("X-Forwarded-Port");
        return filter;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var http = (HttpServletRequest) request;
        // The configured gateway overwrites X-Real-IP. Otherwise Tomcat walks X-Forwarded-For from the right.
        var filter = StringUtils.hasText(http.getHeader("X-Real-IP")) ? realIp : forwardedFor;
        filter.doFilter(request, response, chain);
    }
}
