package com.orionkey.recharge;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

@Component
@RequiredArgsConstructor
public class MockRechargeProvider implements RechargeProvider {
    private final MockRedemptions jobs;
    private final TokenCipher cipher;

    public String code() {
        return "MOCK";
    }

    public Validation validate(Context ctx) {
        var stock = batch(List.of(ctx.card()), ctx.timeoutSeconds()).getFirst();
        return new Validation(
                stock.available(), stock.available() ? null : "cdk_in_use", "mock-validate");
    }

    public Qualification preflight(Context ctx) {
        String reason =
                switch (String.valueOf(ctx.plan())) {
                    case "mock-active" -> "already_active";
                    case "mock-email" -> "email_verification_required";
                    case "mock-expired" -> "credentials_expired";
                    case "mock-grace" -> "subscription_grace_period";
                    case "mock-restricted" -> "account_restricted";
                    default -> null;
                };
        java.time.Instant expiry = java.time.Instant.now().plusSeconds(300);
        String ticket =
                reason == null
                        ? cipher.seal(Long.toString(expiry.getEpochSecond()), ticketContext(ctx))
                        : null;
        return new Qualification(
                reason == null, reason, "mock-preflight", ticket, reason == null ? expiry : null);
    }

    private String ticketContext(Context ctx) {
        return "mock-preflight/" + ctx.requestKey() + "/" + digest(ctx.card()) + "/" + ctx.plan();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Accepted redeem(Context ctx, String ticket) {
        String digest = digest(ctx.card());
        var job = jobs.findById(ctx.requestKey()).orElse(null);
        if (job != null) {
            if (ticket == null
                    || !digest(ticket).equals(job.getTicketDigest())
                    || !digest.equals(job.getCardDigest())
                    || !Objects.equals(ctx.plan(), job.getPlan()))
                throw new Failure("idempotency_conflict", "mock-submit", 0, false);
        } else {
            long expires;
            try {
                expires = Long.parseLong(cipher.open(ticket, ticketContext(ctx)));
            } catch (RuntimeException ex) {
                throw new Failure("invalid_preflight", "mock-submit", 0, false);
            }
            if (expires <= java.time.Instant.now().getEpochSecond())
                throw new Failure("preflight_expired", "mock-submit", 0, false);
            job = new MockRedemption();
            job.setRequestKey(ctx.requestKey());
            job.setPlan(ctx.plan());
            job.setCardDigest(digest);
            job.setTicketDigest(digest(ticket));
            jobs.saveAndFlush(job);
        }
        return new Accepted(ctx.requestKey(), "mock-result-" + ctx.requestKey(), "mock-submit");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ProviderResult result(Context ctx, String token) {
        if (!("mock-result-" + ctx.requestKey()).equals(token))
            throw new Failure("invalid_result_token", null, 0, false);
        return lookup(ctx);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ProviderResult lookup(Context ctx) {
        if (ctx.requestKey().isEmpty()) {
            return jobs.findFirstByCardDigestOrderByCreatedAtDesc(digest(ctx.card()))
                    .map(this::observation)
                    .orElseThrow(() -> new Failure("no_matching_task", "mock-lookup", 0, false));
        }
        var job =
                jobs.findById(ctx.requestKey())
                        .filter(j -> j.getCardDigest().equals(digest(ctx.card())))
                        .orElseThrow(
                                () -> new Failure("no_matching_task", "mock-lookup", 0, false));
        job.setPolls(job.getPolls() + 1);
        return observation(job);
    }

    public List<Stock> batch(List<String> cards, int timeoutSeconds) {
        return cards.stream()
                .map(
                        code ->
                                jobs.findFirstByCardDigestOrderByCreatedAtDesc(digest(code))
                                        .map(
                                                j -> {
                                                    var view = observation(j);
                                                    return new Stock(
                                                            view.stock(), view.releasable());
                                                })
                                        .orElse(new Stock("unused", true)))
                .toList();
    }

    private ProviderResult observation(MockRedemption j) {
        String status = "processing",
                payment = "unknown",
                entitlement = "pending",
                stock = "processing",
                reason = null;
        int progress = 30;
        String plan = String.valueOf(j.getPlan());
        boolean paused = "mock-paused".equals(plan);
        if ("mock-fail".equals(plan)) {
            status = "failed";
            payment = "unpaid";
            stock = "unused";
            reason = "mock_decline";
        } else if ("mock-verify".equals(plan) && j.getPolls() == 1) {
            status = "verifying";
        } else if (j.getPolls() >= 2) {
            status = "completed";
            payment = "paid";
            stock = "used";
            progress = 90;
            if (j.getPolls() >= 3) {
                entitlement = "active";
                progress = 100;
            }
        }
        return new ProviderResult(
                j.getRequestKey(),
                status,
                payment,
                entitlement,
                stock,
                progress,
                paused,
                reason,
                null,
                null,
                "mock-query");
    }

    private String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
