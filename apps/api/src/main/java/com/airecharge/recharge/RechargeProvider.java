package com.airecharge.recharge;

import java.util.List;

/**
 * Network contract contains no account credentials. Only the mock supports authorization and
 * submission.
 */
public interface RechargeProvider {
    String code();

    record Context(
            String requestKey,
            String card,
            String plan,
            int timeoutSeconds,
            int authorizationAttempt) {
        Context(String key, String card, String plan, int timeout) {
            this(key, card, plan, timeout, 1);
        }
    }

    record Accepted(String upstreamId, String resultToken, String requestId) {}

    record Stock(String state, boolean available) {}

    record Validation(boolean eligible, String reason, String requestId) {}

    record Qualification(
            boolean eligible,
            String reason,
            String requestId,
            String ticket,
            java.time.Instant expires,
            String maskedAccount,
            EligibilityChecks checks) {}

    Validation validate(Context input);

    default Qualification preflight(Context input) {
        throw FulfillmentCatalog.bad("真实供应商安全授权未开放");
    }

    default Accepted redeem(Context input, String ticket) {
        throw FulfillmentCatalog.bad("真实供应商安全授权未开放");
    }

    ProviderResult result(Context input, String token);

    ProviderResult lookup(Context input);

    sealed interface SubmissionCheck {
        record Found(ProviderResult result) implements SubmissionCheck {}

        enum Absent implements SubmissionCheck {
            CONFIRMED_UNACCEPTED_UNPAID_AND_UNUSED
        }
    }

    /** Only an authoritative original-request lookup can authorize another submission. */
    default SubmissionCheck checkRateLimitedSubmission(Context ctx) {
        return new SubmissionCheck.Found(lookup(ctx));
    }

    List<Stock> batch(List<String> cards, int timeoutSeconds);

    final class RateLimited extends Failure {
        RateLimited(String requestId, long retryAfter) {
            super("rate_limited", requestId, retryAfter, true);
        }
    }

    class Failure extends RuntimeException {
        final String code, requestId;
        final long retryAfter;
        final boolean transientFailure;

        Failure(String code, String requestId, long retryAfter, boolean transientFailure) {
            super(code);
            this.code = code;
            this.requestId = requestId;
            this.retryAfter = retryAfter;
            this.transientFailure = transientFailure;
        }
    }
}
