package com.airecharge.recharge;

import com.fasterxml.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;

public record ProviderResult(
        String upstreamId,
        String status,
        String payment,
        String entitlement,
        String stock,
        Integer progress,
        boolean paused,
        String reason,
        String verificationUrl,
        Instant verificationExpires,
        String requestId) {
    static String label(JsonNode node, String name) {
        String value = node.path(name).asText("");
        return value.matches("[A-Za-z0-9_-]{1,80}") ? value : null;
    }

    static String state(JsonNode node, String name) {
        String value = label(node, name);
        return value == null ? "unknown" : value.toLowerCase(Locale.ROOT);
    }

    static ProviderResult parse(JsonNode data) {
        JsonNode verification = data.path("verification");
        String url = null;
        Instant expires = null;
        if ("active".equals(verification.path("status").asText())) {
            try {
                URI uri = URI.create(verification.path("url").asText());
                Instant end = Instant.parse(verification.path("expires_at").asText());
                if ("https".equals(uri.getScheme())
                        && "cdk.ai-club.win".equals(uri.getHost())
                        && uri.getRawUserInfo() == null
                        && uri.getPort() == -1
                        && uri.getFragment() == null
                        && uri.getQuery() == null
                        && uri.getRawPath().matches("/verify/[A-Za-z0-9_.~-]{1,512}")
                        && end.isAfter(Instant.now())) {
                    url = uri.toString();
                    expires = end;
                }
            } catch (RuntimeException ignored) {
                /* unusable verification URL */
            }
        }
        JsonNode progress = data.path("progress");
        return new ProviderResult(
                label(data, "root_task_id") != null
                        ? label(data, "root_task_id")
                        : label(data, "task_id"),
                state(data, "status"),
                state(data, "payment_state"),
                state(data, "entitlement_state"),
                state(data, "cdk_status"),
                progress.isIntegralNumber()
                                && progress.canConvertToInt()
                                && progress.intValue() >= 0
                                && progress.intValue() <= 100
                        ? progress.intValue()
                        : null,
                data.path("query_paused").asBoolean(),
                label(data, "failure_code"),
                url,
                expires,
                label(data, "request_id"));
    }

    public boolean releasable() {
        return !paused
                && Set.of("failed", "stopped").contains(status)
                && "unpaid".equals(payment)
                && "unused".equals(stock);
    }

    public String taskState() {
        if (paused) return "MANUAL_REVIEW";
        if (status.equals("completed") && payment.equals("paid") && entitlement.equals("active"))
            return "COMPLETED";
        if (payment.equals("paid") && !entitlement.equals("active")) return "ENTITLEMENT_PENDING";
        if (Set.of("failed", "stopped").contains(status))
            return releasable() ? "FAILED" : "MANUAL_REVIEW";
        return switch (status) {
            case "verifying" -> "VERIFYING";
            case "queued", "processing", "running", "pending" -> "PROCESSING";
            default -> "MANUAL_REVIEW";
        };
    }
}
