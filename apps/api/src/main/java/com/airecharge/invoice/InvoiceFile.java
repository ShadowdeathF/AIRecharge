package com.airecharge.invoice;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity @Table(name="invoice_files") @Getter @NoArgsConstructor
class InvoiceFile {
    @Id private java.util.UUID invoiceId;
    @Column(nullable=false, columnDefinition="bytea") private byte[] content;

    InvoiceFile(java.util.UUID invoiceId, byte[] content) {
        this.invoiceId = invoiceId;
        this.content = content;
    }
}
