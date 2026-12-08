package com.airecharge.recharge;

import com.airecharge.entity.BaseEntity;

import jakarta.persistence.MappedSuperclass;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@MappedSuperclass
public abstract class FulfillmentFields extends BaseEntity {
    private String fulfillmentMode;
    private String providerCode;
    private String upstreamProduct;
    private String upstreamPlan;

    public boolean usesCdkDelivery() {
        return fulfillmentMode == null || "CDK_DELIVERY".equals(fulfillmentMode);
    }
}
