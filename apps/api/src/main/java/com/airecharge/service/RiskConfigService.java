package com.airecharge.service;

import com.airecharge.common.PageResult;

import java.util.Map;

public interface RiskConfigService {

    Map<String, Object> getRiskConfig();

    void updateRiskConfig(Map<String, Object> request);

    PageResult<?> getFlaggedOrders(int page, int pageSize);
}
