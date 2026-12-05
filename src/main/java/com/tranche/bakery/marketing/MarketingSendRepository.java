package com.tranche.bakery.marketing;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MarketingSendRepository extends JpaRepository<MarketingSend, Long> {

    @Query("""
            SELECT s.customer.id AS customerId, MAX(s.sentAt) AS lastSentAt FROM MarketingSend s
            WHERE s.campaign.id = :campaignId GROUP BY s.customer.id
            """)
    List<LastSend> lastSends(@Param("campaignId") Long campaignId);

    interface LastSend {
        Long getCustomerId();
        LocalDateTime getLastSentAt();
    }
}
