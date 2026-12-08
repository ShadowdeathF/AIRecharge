package com.airecharge.invoice;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity @Table(name="invoice_files") @Getter @NoArgsConstructor
class InvoiceFile {
    @Id private java.util.UUID invoiceId;
    @JdbcTypeCode(SqlTypes.LONGVARBINARY)
    @Column(nullable=false, length=16_777_215) private byte[] content;

    InvoiceFile(java.util.UUID invoiceId, byte[] content) {
        this.invoiceId = invoiceId;
        this.content = content;
    }
}
