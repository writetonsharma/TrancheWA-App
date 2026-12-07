package com.tranche.bakery.offer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Pattern;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A website promo code: % off the selling price, live through endsOn (inclusive, IST). */
@Entity
@Table(name = "promo_codes")
@Getter @Setter @NoArgsConstructor
public class PromoCode {

    private static final Pattern FORMAT = Pattern.compile("[A-Z0-9][A-Z0-9-]{2,19}");

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 20)
    private String code;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal percent;

    @Column(name = "ends_on", nullable = false)
    private LocalDate endsOn;

    @Column(length = 200)
    private String note;

    @Column(nullable = false)
    private boolean active = true;

    /** Also discounts categories that are otherwise always full price (e.g. Christmas Specials). */
    @Column(name = "includes_full_price", nullable = false)
    private boolean includesFullPrice;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    @PreUpdate
    void onUpdate() { this.updatedAt = LocalDateTime.now(); }

    public boolean isLiveOn(LocalDate today) {
        return active && !today.isAfter(endsOn);
    }

    /** Upper-cased, trimmed code, or null when it can never be a valid code. */
    public static String normalize(String raw) {
        if (raw == null) return null;
        String code = raw.strip().toUpperCase(Locale.ROOT);
        return FORMAT.matcher(code).matches() ? code : null;
    }
}
