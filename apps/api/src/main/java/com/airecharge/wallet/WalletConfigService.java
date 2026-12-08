package com.airecharge.wallet;

import static com.airecharge.finance.FinanceSupport.bad;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.airecharge.entity.SiteConfig;
import com.airecharge.finance.FinanceSupport;
import com.airecharge.repository.SiteConfigRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.*;
import java.util.*;

@Service
@RequiredArgsConstructor
public class WalletConfigService {
    private static final String KEY = "wallet_recharge_rules";
    private final SiteConfigRepository configs;
    private final FinanceSupport finance;
    private final ObjectMapper mapper;

    public record Config(
            boolean enabled,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            List<BigDecimal> quickAmounts,
            BigDecimal normalRate,
            BigDecimal specialRate) {
        Config withEnabled(boolean value) {
            return new Config(value, minAmount, maxAmount, quickAmounts, normalRate, specialRate);
        }

        BigDecimal rate(String type) {
            return switch (Objects.toString(type, "")) {
                case "NONE" -> BigDecimal.ZERO;
                case "NORMAL" -> normalRate;
                case "SPECIAL" -> specialRate;
                default -> throw bad("发票类型无效");
            };
        }

        BigDecimal surcharge(BigDecimal value, String type) {
            if (!validMoney(value)
                    || value.compareTo(minAmount) < 0
                    || value.compareTo(maxAmount) > 0) throw bad("充值金额超出允许范围或小数位数超过两位");
            return value.multiply(rate(type)).setScale(2, RoundingMode.HALF_UP);
        }
    }

    public static Config defaults() {
        return new Config(
                false,
                BigDecimal.ONE,
                new BigDecimal("10000"),
                List.of(100, 500, 1000, 2000, 5000, 10000).stream()
                        .map(BigDecimal::valueOf)
                        .toList(),
                new BigDecimal("0.05"),
                new BigDecimal("0.10"));
    }

    static boolean validMoney(BigDecimal value) {
        return value != null
                && value.scale() <= 2
                && value.signum() > 0
                && value.compareTo(new BigDecimal("99999999.99")) <= 0;
    }

    private boolean validRate(BigDecimal rate) {
        return rate != null
                && rate.scale() <= 6
                && rate.signum() >= 0
                && rate.compareTo(BigDecimal.ONE) <= 0;
    }

    private Config validated(Config c) {
        if (c == null
                || !validMoney(c.minAmount())
                || !validMoney(c.maxAmount())
                || c.minAmount().compareTo(c.maxAmount()) > 0
                || !validRate(c.normalRate())
                || !validRate(c.specialRate())
                || c.quickAmounts() == null
                || c.quickAmounts().size() > 20) throw bad("充值范围或开票加价配置无效");
        for (BigDecimal value : c.quickAmounts()) c.surcharge(value, "NONE");
        if (c.maxAmount()
                        .add(
                                c.surcharge(c.maxAmount(), "NORMAL")
                                        .max(c.surcharge(c.maxAmount(), "SPECIAL")))
                        .compareTo(new BigDecimal("99999999.99"))
                > 0) throw bad("最大充值实付金额超过订单金额上限");
        return c;
    }

    public Config current() {
        return configs.findByConfigKey(KEY)
                .map(
                        row -> {
                            try {
                                return validated(
                                        mapper.readValue(row.getConfigValue(), Config.class));
                            } catch (Exception ex) {
                                throw bad("充值配置无效，请联系管理员");
                            }
                        })
                .orElseGet(WalletConfigService::defaults);
    }

    @Transactional
    public Config save(Config value, UUID actor) {
        validated(value);
        finance.guard();
        var row = configs.findByConfigKey(KEY).orElseGet(SiteConfig::new);
        Config previous = current();
        row.setConfigKey(KEY);
        row.setConfigGroup("wallet");
        row.setConfigValue(finance.json(value));
        configs.save(row);
        finance.audit("wallet.configure", row.getId(), previous, value, "充值规则", actor);
        return value;
    }

    public Config requireEnabled() {
        var config = current();
        if (!config.enabled()) throw bad("余额充值和支付尚未开启");
        return config;
    }
}
