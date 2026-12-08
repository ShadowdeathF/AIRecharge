package com.airecharge.invoice;

import com.airecharge.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.util.UUID;

@Entity @Table(name="invoice_profiles") @Getter @Setter
public class InvoiceProfile extends BaseEntity {
    @Column(nullable=false) private UUID userId;
    @Column(nullable=false) private String invoiceType;
    @Embedded private InvoiceDetails details;
}
