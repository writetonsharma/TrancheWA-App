package com.tranche.bakery.marketing;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A marketing message type: one Meta-approved MARKETING template (image header, {{1}} = first name). */
@Entity
@Table(name = "marketing_campaigns")
@Getter @Setter @NoArgsConstructor
public class MarketingCampaign {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(nullable = false, length = 100)
    private String templateName;

    @Column(nullable = false, length = 10)
    private String languageCode = "en";

    @Column(columnDefinition = "TEXT")
    private String bodyPreview;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ButtonLayout buttonLayout = ButtonLayout.WEBSITE_LINK;

    @Column(length = 500)
    private String defaultImageUrl;

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    /**
     * The template's button order as approved in Meta. A null payload is a static website-link button,
     * which takes no send-time parameter.
     */
    public enum ButtonLayout {
        WEBSITE_LINK("Website link + Stop promotions", null, "stop_promotions"),
        ORDER_NOW_REPLY("Order now (reply) + Stop promotions", "order_now", "stop_promotions");

        private final String label;
        private final List<String> payloads;

        ButtonLayout(String label, String... payloads) {
            this.label = label;
            this.payloads = Collections.unmodifiableList(Arrays.asList(payloads));
        }

        public String getLabel() { return label; }
        public List<String> payloads() { return payloads; }
    }
}
