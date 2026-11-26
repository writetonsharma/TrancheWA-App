package com.tranche.bakery.offer;

/**
 * Stacking group. Within a group only the single best-for-customer offer applies.
 * DISCOUNT stacks with one perk; a DELIVERY offer replaces the GIFT (step-up), so an
 * order gets free delivery or the gift, never both. This keeps overlaps deterministic.
 */
public enum OfferGroup {
    DISCOUNT,   // subtotal discounts (percent/amount off)
    DELIVERY,   // delivery perks (free delivery)
    GIFT        // complimentary items
}
