package com.airecharge.wallet;

import com.airecharge.common.ApiResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/admin/wallet")
@RequiredArgsConstructor
public class AdminWalletController {
    private final WalletService wallets;
    private final WalletConfigService settings;
    private final WalletRechargeService recharges;
    private final PaidOrderService payments;
    private final WalletFinanceService finance;

    @GetMapping("/accounts")
    public ApiResponse<?> accounts(
            @RequestParam(name = "user_id", required = false) UUID user,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int size) {
        return ApiResponse.success(wallets.accounts(user, page, size));
    }

    @GetMapping("/transactions")
    public ApiResponse<?> transactions(
            @RequestParam(name = "user_id", required = false) UUID user,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int size) {
        return ApiResponse.success(wallets.transactions(user, page, size));
    }

    @GetMapping("/recharges")
    public ApiResponse<?> recharges(
            @RequestParam(name = "user_id", required = false) UUID user,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int size) {
        return ApiResponse.success(recharges.list(user, page, size));
    }

    public record Adjustment(String type, BigDecimal amount, String reason, UUID requestId) {}

    @PostMapping("/accounts/{id}/adjust")
    public ApiResponse<?> adjust(@PathVariable UUID id, @RequestBody Adjustment input) {
        return ApiResponse.success(
                wallets.adjust(
                        id,
                        WalletController.owner(),
                        input.type(),
                        input.amount(),
                        input.reason(),
                        input.requestId()));
    }

    public record AccountStatus(String status, String reason) {}

    @PutMapping("/accounts/{id}/status")
    public ApiResponse<?> status(@PathVariable UUID id, @RequestBody AccountStatus input) {
        return ApiResponse.success(
                wallets.changeStatus(id, input.status(), input.reason(), WalletController.owner()));
    }

    public record Refund(String reason) {}

    @PostMapping("/orders/{id}/refund")
    public ApiResponse<?> refund(@PathVariable UUID id, @RequestBody Refund input) {
        return ApiResponse.success(
                Map.of("status", payments.refund(id, WalletController.owner(), input.reason())));
    }

    @GetMapping("/config")
    public ApiResponse<?> config() {
        return ApiResponse.success(settings.current());
    }

    @PutMapping("/config")
    public ApiResponse<?> configure(@RequestBody WalletConfigService.Config config) {
        return ApiResponse.success(settings.save(config, WalletController.owner()));
    }

    @GetMapping("/summary")
    public ApiResponse<?> summary(
            @RequestParam(required = false) LocalDate start,
            @RequestParam(required = false) LocalDate end,
            @RequestParam(name = "user_id", required = false) UUID user,
            @RequestParam(name = "payment_method", required = false) String method,
            @RequestParam(name = "product_id", required = false) UUID product,
            @RequestParam(name = "provider_code", required = false) String provider) {
        LocalDate today = LocalDate.now(com.airecharge.finance.FinanceSupport.ZONE);
        return ApiResponse.success(
                finance.summary(
                        new WalletFinanceService.Filter(
                                start == null ? today.withDayOfMonth(1) : start,
                                end == null ? today : end,
                                user,
                                method,
                                product,
                                provider)));
    }

    @PostMapping("/reconcile")
    public ApiResponse<?> reconcile(@RequestBody WalletFinanceService.Statement statement) {
        return ApiResponse.success(finance.reconcile(statement));
    }
}
