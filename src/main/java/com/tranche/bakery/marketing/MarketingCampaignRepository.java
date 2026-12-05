package com.tranche.bakery.marketing;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketingCampaignRepository extends JpaRepository<MarketingCampaign, Long> {
    List<MarketingCampaign> findAllByOrderByIdAsc();
}
