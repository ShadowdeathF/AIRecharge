package com.airecharge.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "card_import_batches")
public class CardImportBatch extends BaseEntity {

    @Column(nullable = false)
    private UUID productId;

    private UUID specId;

    /** Actual procurement receipt used to attribute the cost of delivered keys. */
    private UUID procurementLotId;

    @Column(nullable = false)
    private UUID importedBy;

    private int totalCount;

    private int successCount;

    private int failCount;

    @Column(columnDefinition = "TEXT")
    private String failDetail;
}
