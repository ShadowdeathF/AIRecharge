package com.airecharge.wallet;

import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/wallet")
@RequiredArgsConstructor
public class WalletController {
    private final WalletService wallets;
    private final WalletRechargeService recharges;
    private final WalletConfigService settings;

    @GetMapping
    public ApiResponse<?> account() {
        return ApiResponse.success(wallets.account(owner()));
    }

    @GetMapping("/config")
    public ApiResponse<?> config() {
        wallets.lockActiveUser(owner());
        return ApiResponse.success(settings.current());
    }

    @PostMapping("/recharges")
    public ApiResponse<?> recharge(
            @RequestBody WalletRechargeService.Input input, HttpServletRequest request) {
        return ApiResponse.success(recharges.create(owner(), input, request.getRemoteAddr()));
    }

    @GetMapping("/recharges")
    public ApiResponse<?> orders(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int size) {
        UUID id = wallets.lockActiveUser(owner()).getId();
        return ApiResponse.success(recharges.list(id, page, size));
    }

    @GetMapping("/transactions")
    public ApiResponse<?> transactions(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(name = "page_size", defaultValue = "20") int size) {
        UUID id = wallets.lockActiveUser(owner()).getId();
        return ApiResponse.success(wallets.transactions(id, page, size));
    }

    static UUID owner() {
        UUID id = RequestContext.getUserId();
        if (id == null) throw com.airecharge.finance.FinanceSupport.bad("请先登录");
        return id;
    }
}
