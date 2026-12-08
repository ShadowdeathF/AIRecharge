package com.airecharge.invoice;

import com.airecharge.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.NoArgsConstructor;
import java.util.UUID;

@Entity @Table(name="invoice_events") @NoArgsConstructor
class InvoiceEvent extends BaseEntity {
    @Column(nullable=false) private UUID invoiceId;
    @Column(nullable=false) private UUID actorId;
    @Column(nullable=false) private String action;
    @Column(length=500) private String reason;

    InvoiceEvent(UUID invoiceId, UUID actorId, String action, String reason) {
        this.invoiceId = invoiceId;
        this.actorId = actorId;
        this.action = action;
        this.reason = reason;
    }
}
