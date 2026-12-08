package com.airecharge.wallet;

import static com.airecharge.finance.FinanceSupport.bad;

import com.airecharge.common.PageResult;
import com.airecharge.entity.User;
import com.airecharge.finance.FinanceSupport;
import com.airecharge.repository.UserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional
public class WalletService {
    private final WalletRepository wallets;
    private final UserRepository users;
    private final WalletLedgerRepository ledger;
    private final FinanceSupport finance;

    // The user row exists even for pre-upgrade users who have not opened their wallet yet.
    private User lockUser(UUID userId) {
        if (userId == null) throw bad("请先登录账户");
        return users.lockWalletOwner(userId).orElseThrow(() -> bad("账户不存在"));
    }

    public User lockActiveUser(UUID userId) {
        var user = lockUser(userId);
        if (user.getIsDeleted() != 0) throw bad("账户已停用");
        return user;
    }

    public UserWallet account(UUID userId) {
        lockActiveUser(userId);
        return walletAfterUserLock(userId);
    }

    private UserWallet walletAfterUserLock(UUID userId) {
        return wallets.findById(userId)
                .orElseGet(
                        () -> {
                            var row = new UserWallet();
                            row.setUserId(userId);
                            return wallets.save(row);
                        });
    }

    public WalletTransaction adjust(
            UUID userId,
            UUID admin,
            String type,
            BigDecimal amount,
            String reason,
            UUID requestId) {
        if (admin == null
                || requestId == null
                || !Set.of("FREEZE", "UNFREEZE", "ADJUST").contains(Objects.toString(type, "")))
            throw bad("调整类型、操作员或请求编号无效");
        String note = FinanceSupport.text(reason, 500, "调整原因");
        if (amount == null || (!"ADJUST".equals(type) && amount.signum() <= 0))
            throw bad("冻结及解冻金额必须大于零");
        var signed = "FREEZE".equals(type) ? amount.negate() : amount;
        return post(userId, type, requestId, signed, admin, note);
    }

    WalletTransaction post(
            UUID userId, String type, UUID business, BigDecimal delta, UUID actor, String reason) {
        if (delta == null
                || delta.signum() == 0
                || delta.abs().compareTo(new BigDecimal("999999999999.99")) > 0
                || delta.scale() > 2) throw bad("流水金额无效");
        // Disabling login blocks new spending, but an existing verified payment or refund is still
        // owed.
        if ("RECHARGE".equals(type) || "REFUND".equals(type)) lockUser(userId);
        else lockActiveUser(userId);
        var wallet = walletAfterUserLock(userId);
        var previous =
                ledger.findByUserIdAndTransactionTypeAndBusinessOrderId(userId, type, business);
        if (previous.isPresent()) {
            var row = previous.get();
            if (row.getAmount().compareTo(delta) != 0
                    || !Objects.equals(row.getActorId(), actor)
                    || !Objects.equals(row.getRemark(), reason)) throw bad("幂等编号已用于不同的资金请求");
            return row;
        }
        if ("PURCHASE".equals(type) && !"ACTIVE".equals(wallet.getStatus())) throw bad("账户暂不能消费");
        if ("REFUND".equals(type)) {
            var charge =
                    ledger.findByUserIdAndTransactionTypeAndBusinessOrderId(
                            userId, "PURCHASE", business);
            if (charge.isEmpty() || charge.get().getAmount().negate().compareTo(delta) != 0)
                throw bad("原订单缺少匹配的消费流水，请核查");
        }
        BigDecimal before = wallet.getAvailableBalance(), frozenBefore = wallet.getFrozenBalance();
        BigDecimal after = before.add(delta), frozenAfter = frozenBefore;
        switch (type) {
            case "RECHARGE" -> wallet.setTotalRecharged(wallet.getTotalRecharged().add(delta));
            case "PURCHASE" -> wallet.setTotalSpent(wallet.getTotalSpent().subtract(delta));
            case "REFUND" -> wallet.setTotalRefunded(wallet.getTotalRefunded().add(delta));
            case "FREEZE", "UNFREEZE" -> frozenAfter = frozenBefore.subtract(delta);
            case "ADJUST" -> {}
            default -> throw new IllegalArgumentException("Unknown wallet operation");
        }
        if (after.signum() < 0) throw bad("可用余额不足，请前往账户充值");
        if (frozenAfter.signum() < 0) throw bad("冻结余额不足");
        wallet.setAvailableBalance(after);
        wallet.setFrozenBalance(frozenAfter);
        var tx = new WalletTransaction();
        tx.setUserId(userId);
        tx.setTransactionType(type);
        tx.setBusinessOrderId(business);
        tx.setAmount(delta);
        tx.setBalanceBefore(before);
        tx.setBalanceAfter(after);
        tx.setFrozenBefore(frozenBefore);
        tx.setFrozenAfter(frozenAfter);
        tx.setActorId(actor);
        tx.setRemark(reason);
        ledger.save(tx);
        if (actor != null)
            finance.audit(
                    "wallet." + type.toLowerCase(Locale.ROOT),
                    business,
                    before,
                    after,
                    reason,
                    actor);
        return tx;
    }

    public UserWallet changeStatus(UUID userId, String status, String reason, UUID actor) {
        if (!Set.of("ACTIVE", "SUSPENDED").contains(Objects.toString(status, "")) || actor == null)
            throw bad("账户状态无效");
        var note = FinanceSupport.text(reason, 500, "状态变更原因");
        var wallet = account(userId);
        if (!wallet.getStatus().equals(status)) {
            finance.audit("wallet.status", userId, wallet.getStatus(), status, note, actor);
            wallet.setStatus(status);
        }
        return wallet;
    }

    static PageRequest page(int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw bad("分页参数无效");
        return PageRequest.of(page - 1, size);
    }

    @Transactional(readOnly = true)
    public PageResult<WalletTransaction> transactions(UUID userId, int page, int size) {
        var request = page(page, size).withSort(Sort.by("createdAt", "id").descending());
        var rows = userId == null ? ledger.findAll(request) : ledger.findByUserId(userId, request);
        return PageResult.of(rows, rows.getContent());
    }

    public PageResult<UserWallet> accounts(UUID userId, int page, int size) {
        if (userId != null) {
            page(page, size);
            lockUser(
                    userId); // Administrators can reconcile the balance after a user's login is
                             // disabled.
            return PageResult.of(List.of(walletAfterUserLock(userId)), page, size, 1);
        }
        var rows = wallets.findAll(page(page, size).withSort(Sort.by("userId")));
        return PageResult.of(rows, rows.getContent());
    }
}
