package com.tranche.bakery.customer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CustomerRepository extends JpaRepository<Customer, Long> {
    Optional<Customer> findByPhone(String phone);
    List<Customer> findByPhoneContainingOrNameContainingIgnoreCase(String phone, String name);

    List<Customer> findAllByOrderByCreatedAtDesc();

    @Query("SELECT c FROM Customer c WHERE c.pricingOverride IS NOT NULL OR SIZE(c.categoryPrices) > 0 OR SIZE(c.itemPrices) > 0 OR c.subscriptionEligible = true ORDER BY c.overrideExpiresAt ASC NULLS LAST")
    List<Customer> findAllWithPricingOverride();

    // Everyone who has placed a real (non-draft) order or signed in on the website — the marketing
    // broadcast audience. Opt-in status is shown per row; the broadcast skips anyone who has opted out.
    @Query("""
            SELECT DISTINCT c FROM Customer c
            WHERE c.lastWebActivityAt IS NOT NULL
               OR EXISTS (SELECT o FROM Order o WHERE o.customer = c AND o.status <> com.tranche.bakery.order.OrderStatus.DRAFT)
            ORDER BY c.createdAt DESC
            """)
    List<Customer> findMarketingAudience();

    // Ghosts have no name, pricing/F&F flag, orders, subscriptions, admin messages or feedback,
    // and are dormant on both channels. Hold the customer lock through deletion; authentication
    // locks customer before sessions too, preventing selection/deletion races and lock inversion.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT c FROM Customer c
            WHERE (c.name IS NULL OR TRIM(c.name) = '')
              AND c.pricingOverride IS NULL
              AND SIZE(c.categoryPrices) = 0
              AND SIZE(c.itemPrices) = 0
              AND c.subscriptionEligible = false
              AND c.createdAt < :cutoff
              AND (c.lastInboundAt IS NULL OR c.lastInboundAt < :cutoff)
              AND (c.lastWebActivityAt IS NULL OR c.lastWebActivityAt < :cutoff)
              AND NOT EXISTS (SELECT o FROM Order o WHERE o.customer = c)
              AND NOT EXISTS (SELECT s FROM Subscription s WHERE s.customer = c)
              AND NOT EXISTS (SELECT m FROM AdminMessage m WHERE m.customer = c)
              AND NOT EXISTS (SELECT f FROM Feedback f WHERE f.customer = c)
            """)
    List<Customer> findStaleGhosts(@Param("cutoff") LocalDateTime cutoff);
}
