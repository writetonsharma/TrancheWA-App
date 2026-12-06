package com.tranche.bakery.marketing;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MarketingSendRepository extends JpaRepository<MarketingSend, Long> {

    /** Every send of one message type, oldest first, so the last row per customer is the latest. */
    @Query("""
            SELECT s.customer.id AS customerId, s.sentAt AS sentAt, s.deliveryStatus AS deliveryStatus,
                   s.failureCode AS failureCode
            FROM MarketingSend s WHERE s.campaign.id = :campaignId ORDER BY s.sentAt ASC, s.id ASC
            """)
    List<SendRow> sendsOldestFirst(@Param("campaignId") Long campaignId);

    Optional<MarketingSend> findFirstByWaMessageIdOrderByIdDesc(String waMessageId);

    interface SendRow {
        Long getCustomerId();
        LocalDateTime getSentAt();
        String getDeliveryStatus();
        String getFailureCode();
    }
}
