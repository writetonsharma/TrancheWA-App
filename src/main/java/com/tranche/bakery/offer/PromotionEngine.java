package com.tranche.bakery.offer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Deterministic, config-driven promotions engine.
 *
 * Pipeline (fixed stages so overlaps never depend on ordering):
 *   1. DISCOUNT group  -> best percentage off the list subtotal; then the customer
 *                         keeps whichever is cheaper, this vs any bespoke admin rate.
 *   2. DELIVERY group  -> threshold evaluated against the DISCOUNTED subtotal.
 *   3. GIFT group      -> threshold evaluated against the DISCOUNTED subtotal.
 *
 * Within each group only one offer wins (best-for-customer). Discount stacks with one perk:
 * a free-delivery offer REPLACES the gift (step-up), so an order never gets both. Adding,
 * rotating or pausing an offer is data-only via the admin Offers page.
 */
@Component
@RequiredArgsConstructor
public class PromotionEngine {

    private final OfferRepository offerRepository;

    public record Perks(boolean freeDelivery, String deliveryLabel, String giftLabel) {}

    private List<Offer> liveOffers() {
        LocalDateTime now = LocalDateTime.now();
        return offerRepository.findAllByOrderByDisplayOrderAsc().stream()
                .filter(o -> o.isLiveAt(now))
                .toList();
    }

    /** Stages 2-3 alone, for an items total priced outside the engine (a promo code). */
    public Perks perks(BigDecimal itemsTotal, boolean customerFreeDelivery, boolean overrideActive) {
        return perks(liveOffers(), itemsTotal, customerFreeDelivery, overrideActive);
    }

    /** Customer-facing line explaining the one-perk rule, or null unless both perks are live as a step-up. */
    public String perkNote() {
        BigDecimal giftOver = null;
        BigDecimal deliveryOver = null;
        for (Offer o : liveOffers()) {
            BigDecimal t = o.getThresholdAmount();
            if (t == null) continue;
            if (o.getStackGroup() == OfferGroup.GIFT && o.getKind() == OfferKind.FREE_ITEM_OVER
                    && (giftOver == null || t.compareTo(giftOver) < 0)) giftOver = t;
            if (o.getStackGroup() == OfferGroup.DELIVERY && o.getKind() == OfferKind.FREE_DELIVERY_OVER
                    && (deliveryOver == null || t.compareTo(deliveryOver) < 0)) deliveryOver = t;
        }
        if (giftOver == null || deliveryOver == null || giftOver.compareTo(deliveryOver) >= 0) return null;
        return "One perk per order: a free roll from \u20B9" + giftOver.stripTrailingZeros().toPlainString()
                + ", or free delivery from \u20B9" + deliveryOver.stripTrailingZeros().toPlainString()
                + " instead of the roll.";
    }

    public PromoResult evaluate(PromoContext ctx) {
        List<Offer> live = liveOffers();

        BigDecimal listSubtotal = ctx.listSubtotal() == null ? BigDecimal.ZERO : ctx.listSubtotal();
        BigDecimal discountBase = ctx.discountableSubtotal() == null ? listSubtotal : ctx.discountableSubtotal();
        List<String> applied = new ArrayList<>();

        // --- Stage 1: DISCOUNT group (best percentage off) ---
        BigDecimal bestDiscount = BigDecimal.ZERO;
        String discountLabel = null;
        int bestPriority = Integer.MIN_VALUE;
        for (Offer o : live) {
            if (o.getStackGroup() != OfferGroup.DISCOUNT || o.getKind() != OfferKind.PERCENT_OFF) continue;
            if (o.getPercent() == null) continue;
            BigDecimal d = discountBase.multiply(o.getPercent())
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
            if (d.compareTo(bestDiscount) > 0
                    || (d.compareTo(bestDiscount) == 0 && o.getPriority() > bestPriority && d.signum() > 0)) {
                bestDiscount = d;
                discountLabel = o.getLabel();
                bestPriority = o.getPriority();
            }
        }

        BigDecimal itemsTotal = listSubtotal.subtract(bestDiscount);

        // Bespoke admin per-customer rate: customer keeps whichever is cheaper.
        if (ctx.overrideTotal() != null && ctx.overrideTotal().compareTo(itemsTotal) < 0) {
            itemsTotal = ctx.overrideTotal();
            discountLabel = "Special rate";
        }
        if (itemsTotal.signum() < 0) itemsTotal = BigDecimal.ZERO;

        BigDecimal discountAmount = listSubtotal.subtract(itemsTotal);
        if (discountLabel != null && discountAmount.signum() > 0) applied.add(discountLabel);

        Perks perks = perks(live, itemsTotal, ctx.customerFreeDelivery(), ctx.overrideTotal() != null);
        if (perks.deliveryLabel() != null) applied.add(perks.deliveryLabel());
        if (perks.giftLabel() != null) applied.add(perks.giftLabel());

        return new PromoResult(itemsTotal, discountAmount, discountLabel,
                perks.freeDelivery(), perks.deliveryLabel(), perks.giftLabel(), applied);
    }

    private static Perks perks(List<Offer> live, BigDecimal itemsTotal, boolean customerFreeDelivery,
                               boolean overrideActive) {
        // --- Stage 2: DELIVERY group (threshold on discounted subtotal) ---
        boolean freeDelivery = customerFreeDelivery;
        String deliveryLabel = null;
        // A customer who already has free delivery gains nothing from the offer, so they keep the gift.
        for (Offer o : customerFreeDelivery ? List.<Offer>of() : live) {
            if (o.getStackGroup() != OfferGroup.DELIVERY || o.getKind() != OfferKind.FREE_DELIVERY_OVER) continue;
            if (o.getThresholdAmount() == null) continue;
            if (itemsTotal.compareTo(o.getThresholdAmount()) >= 0) {
                freeDelivery = true;
                deliveryLabel = o.getLabel();
                break; // one delivery perk is enough
            }
        }

        // --- Stage 3: GIFT group (threshold on discounted subtotal) ---
        // Customers on a bespoke F&F rate already get their discount, so they don't also get the gift.
        String giftLabel = null;
        if (!overrideActive && deliveryLabel == null) {
            int giftPriority = Integer.MIN_VALUE;
            for (Offer o : live) {
                if (o.getStackGroup() != OfferGroup.GIFT || o.getKind() != OfferKind.FREE_ITEM_OVER) continue;
                if (o.getThresholdAmount() == null) continue;
                if (itemsTotal.compareTo(o.getThresholdAmount()) >= 0 && o.getPriority() > giftPriority) {
                    giftLabel = (o.getGiftLabel() != null && !o.getGiftLabel().isBlank())
                            ? o.getGiftLabel() : o.getLabel();
                    giftPriority = o.getPriority();
                }
            }
        }
        return new Perks(freeDelivery, deliveryLabel, giftLabel);
    }
}
