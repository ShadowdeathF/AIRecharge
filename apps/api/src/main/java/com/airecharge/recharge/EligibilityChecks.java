package com.airecharge.recharge;

import jakarta.persistence.Embeddable;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Embeddable
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class EligibilityChecks {
    private Boolean authorizationValid;
    private Boolean emailVerified;
    private Boolean personalAccount;
    private Boolean activeSubscription;
    private Boolean gracePeriod;
    private Boolean accountRestricted;
    private Boolean taskInProgress;
}
