package com.tranche.bakery.marketing;

import java.time.LocalDateTime;

import com.tranche.bakery.customer.Customer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "marketing_sends")
@Getter @Setter @NoArgsConstructor
public class MarketingSend {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "campaign_id", nullable = false)
    private MarketingCampaign campaign;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id", nullable = false)
    private Customer customer;

    // The photo URL, or "upload: <file name>" for a one-off upload.
    @Column(length = 500)
    private String imageRef;

    @Column(nullable = false, updatable = false)
    private LocalDateTime sentAt = LocalDateTime.now();

    // WhatsApp message id (wamid) returned on accept; delivery statuses from the webhook match on it.
    @Column(length = 200)
    private String waMessageId;

    // ACCEPTED, SENT, DELIVERED, READ or FAILED; null for sends recorded before tracking existed.
    @Column(length = 20)
    private String deliveryStatus;

    // Meta error code when FAILED (e.g. 131049 = Meta's per-user marketing limit).
    @Column(length = 20)
    private String failureCode;

    private LocalDateTime statusUpdatedAt;
}
