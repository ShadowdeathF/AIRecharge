package com.airecharge.invoice;

import com.airecharge.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

@Entity @Getter @Setter
@Table(name = "invoice_applications", indexes = {
    @Index(name="idx_invoice_user_created",columnList="user_id,created_at"),
    @Index(name="idx_invoice_status_created",columnList="status,created_at")
})
public class InvoiceApplication extends BaseEntity {
    public enum Status { PENDING, PROCESSING, ISSUED, REJECTED, CANCELLED }
    @Column(nullable=false) private UUID userId;
    @Column(nullable=false, unique=true) private UUID orderId;
    @Column(nullable=false) private String source;
    @Column(nullable=false) private String invoiceType;
    @Embedded private InvoiceDetails details;
    @Column(nullable=false,precision=18,scale=2) private BigDecimal paidAmount;
    @Column(nullable=false,precision=18,scale=2) private BigDecimal surcharge;
    @Column(nullable=false,precision=18,scale=2) private BigDecimal requestedAmount;
    @Column(precision=18,scale=2) private BigDecimal issuedAmount;
    @Enumerated(EnumType.STRING) @Column(nullable=false) private Status status = Status.PENDING;
    @Column(unique=true) private String invoiceNumber;
    private LocalDateTime issuedAt;
    @Column(length=500) private String reason;
}
