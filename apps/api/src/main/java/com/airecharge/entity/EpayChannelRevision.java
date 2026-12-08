package com.airecharge.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.Immutable;
import java.util.UUID;

/** Server-only merchant settings used to verify payments made before a channel change. */
@Entity
@Immutable
@Table(name = "epay_channel_revision")
public class EpayChannelRevision {
    @Id private UUID id;
    @Column(nullable = false) private UUID channelId;
    @Column(nullable = false) private String channelCode;
    @Column(nullable = false, columnDefinition = "text") private String configData;

    protected EpayChannelRevision() {}

    public EpayChannelRevision(PaymentChannel channel) {
        id = UUID.randomUUID();
        channelId = channel.getId();
        channelCode = channel.getChannelCode();
        configData = channel.getConfigData();
    }

    public UUID getId() { return id; }
    public String getChannelCode() { return channelCode; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getConfigData() { return configData; }
}
