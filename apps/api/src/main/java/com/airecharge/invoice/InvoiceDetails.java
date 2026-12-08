package com.airecharge.invoice;

import jakarta.persistence.Embeddable;
import lombok.Getter;
import lombok.Setter;

@Embeddable @Getter @Setter
public class InvoiceDetails {
    private String title;
    private String taxId;
    private String email;
    private String address;
    private String phone;
    private String bankName;
    private String bankAccount;
}
