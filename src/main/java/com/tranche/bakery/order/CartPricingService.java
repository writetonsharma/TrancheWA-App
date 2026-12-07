package com.tranche.bakery.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.menu.MenuItem;
import com.tranche.bakery.offer.BatchDiscountBand;
import com.tranche.bakery.offer.BatchDiscountService;
import com.tranche.bakery.offer.PromoContext;
import com.tranche.bakery.offer.PromoResult;
import com.tranche.bakery.offer.PromotionEngine;

import lombok.RequiredArgsConstructor;

/** Read-only pricing shared by persisted orders and unreserved website previews. */
@Service
@RequiredArgsConstructor
public class CartPricingService {
    private final PromotionEngine promotionEngine;
    private final BatchDiscountService batchDiscountService;
    private final OrderRepository orderRepository;

    @Value("${bakery.order.delivery-charge:65}")
    private BigDecimal deliveryCharge;

    /** Subtotal is the caller's list-price snapshot, NOT a recalculation at today's menu price. */
    public record Line(MenuItem item, int quantity, BigDecimal subtotal) {}

    /** A website promo code: percent off the selling price of discountable lines, or of every line. */
    public record CodeDiscount(String code, BigDecimal percent, boolean includesFullPrice) {
        public CodeDiscount(String code, BigDecimal percent) {
            this(code, percent, false);
        }
    }

    /** promoCode is set only when a CodeDiscount beat the customer's normal price. */
    public record Price(BigDecimal listSubtotal, BigDecimal discountAmount, String discountLabel,
                        BigDecimal batchDiscountAmount, String batchDiscountLabel,
                        BigDecimal deliveryCharge, String giftLabel, BigDecimal creditApplied,
                        BigDecimal totalAmount, List<BigDecimal> specialUnitPrices, String promoCode) {
        /** Website empty baskets incur no fee/perks; legacy empty-order behaviour is unchanged. */
        public static Price empty() {
            return new Price(BigDecimal.ZERO, BigDecimal.ZERO, null, BigDecimal.ZERO, null,
                    BigDecimal.ZERO, null, BigDecimal.ZERO, BigDecimal.ZERO, List.of(), null);
        }
    }

    /** Customer-facing one-perk-per-order line (roll vs free delivery), or null when not both live. */
    public String perkNote() {
        return promotionEngine.perkNote();
    }

    /**
     * No persistence, reservation, credit consumption or payment calls. An order ID excludes
     * its existing demand from batch calculations; a website preview passes null.
     */
    public Price price(List<Line> lines, Customer customer, LocalDate date, Long excludeOrderId) {
        return price(lines, customer, date, excludeOrderId, null);
    }

    /** A code never stacks: the customer pays the lower of their normal price and the code price. */
    public Price price(List<Line> lines, Customer customer, LocalDate date, Long excludeOrderId, CodeDiscount code) {
        BigDecimal listSubtotal = lines.stream().map(Line::subtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discountableSubtotal = lines.stream().filter(CartPricingService::discountable)
                .map(Line::subtotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal overrideTotal = null;
        List<BigDecimal> overrideUnits = new ArrayList<>();
        boolean freeDeliveryFlag = false;
        int completedOrders = 0;
        if (customer != null) {
            if (customer.hasActiveOverride()) {
                overrideTotal = BigDecimal.ZERO;
                for (Line line : lines) {
                    MenuItem item = line.item();
                    String name = item != null ? item.getName() : null;
                    String category = item != null && item.getCategory() != null
                            ? item.getCategory().getName() : null;
                    BigDecimal unit = discountable(line)
                            ? customer.unitPriceFor(name, category)
                            : customer.specificUnitPriceFor(name, category);
                    BigDecimal charged = unit != null
                            ? unit.multiply(BigDecimal.valueOf(line.quantity())) : line.subtotal();
                    overrideTotal = overrideTotal.add(charged);
                    overrideUnits.add(charged.compareTo(line.subtotal()) != 0 ? unit : null);
                }
            }
            freeDeliveryFlag = customer.isFreeDelivery();
            completedOrders = (int) orderRepository.countByCustomerIdAndStatus(
                    customer.getId(), OrderStatus.COMPLETED);
        }

        PromoResult promo = promotionEngine.evaluate(
                new PromoContext(listSubtotal, discountableSubtotal, overrideTotal, freeDeliveryFlag, completedOrders));
        boolean specialRateWon = overrideTotal != null && promo.itemsTotal().compareTo(overrideTotal) == 0
                && "Special rate".equals(promo.discountLabel());
        BigDecimal discountAmount = promo.discountAmount();
        String discountLabel = promo.discountLabel();
        List<BigDecimal> specialUnitPrices = specialRateWon
                ? Collections.unmodifiableList(overrideUnits)
                : Collections.nCopies(lines.size(), null);
        BigDecimal fee = promo.freeDelivery() ? BigDecimal.ZERO : deliveryCharge;
        BigDecimal itemsTotal = promo.itemsTotal();
        BigDecimal batchDiscount = BigDecimal.ZERO;
        String batchLabel = null;
        boolean overrideActive = customer != null && customer.hasActiveOverride();
        if (date != null && !overrideActive && discountableSubtotal.signum() > 0) {
            // Full-price lines pass through stage 1 untouched, so the ratio covers discountable lines only.
            BigDecimal discountedRatio = itemsTotal.subtract(listSubtotal.subtract(discountableSubtotal))
                    .divide(discountableSubtotal, 10, RoundingMode.HALF_UP);
            for (Line line : lines) {
                int qty = line.quantity();
                if (qty <= 0 || !discountable(line)) continue;
                // Band lookup intentionally uses the current menu price; the monetary basis
                // remains the stored line subtotal, exactly as in OrderService before extraction.
                BigDecimal price = line.item().getPrice();
                BatchDiscountBand band = batchDiscountService.bandFor(price);
                if (band == null) continue;
                long units = batchDiscountService.discountableUnits(
                        line.item().getId(), price, date, qty, excludeOrderId);
                if (units <= 0) continue;
                BigDecimal discountedPerUnit = line.subtotal().multiply(discountedRatio)
                        .divide(BigDecimal.valueOf(qty), 10, RoundingMode.HALF_UP);
                batchDiscount = batchDiscount.add(discountedPerUnit
                        .multiply(BigDecimal.valueOf(units)).multiply(band.getPercent())
                        .divide(BigDecimal.valueOf(100), 10, RoundingMode.HALF_UP));
                batchLabel = "Batch discount";
            }
            batchDiscount = batchDiscount.setScale(0, RoundingMode.HALF_UP);
        }
        if (batchDiscount.signum() > 0) {
            itemsTotal = itemsTotal.subtract(batchDiscount);
            if (itemsTotal.signum() < 0) itemsTotal = BigDecimal.ZERO;
        } else {
            batchDiscount = BigDecimal.ZERO;
            batchLabel = null;
        }

        String giftLabel = promo.giftLabel();
        String appliedCode = null;
        BigDecimal codeBase = code == null ? BigDecimal.ZERO
                : code.includesFullPrice() ? listSubtotal : discountableSubtotal;
        if (code != null && codeBase.signum() > 0) {
            BigDecimal codeDiscount = codeBase.multiply(code.percent())
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
            BigDecimal codeItemsTotal = listSubtotal.subtract(codeDiscount);
            if (codeItemsTotal.compareTo(itemsTotal) < 0) {
                itemsTotal = codeItemsTotal;
                discountAmount = codeDiscount;
                discountLabel = code.code() + " (" + code.percent().stripTrailingZeros().toPlainString() + "% off)";
                batchDiscount = BigDecimal.ZERO;
                batchLabel = null;
                specialUnitPrices = Collections.nCopies(lines.size(), null);
                appliedCode = code.code();
                PromotionEngine.Perks perks = promotionEngine.perks(itemsTotal, freeDeliveryFlag, overrideTotal != null);
                fee = perks.freeDelivery() ? BigDecimal.ZERO : deliveryCharge;
                giftLabel = perks.giftLabel();
            }
        }

        BigDecimal gross = itemsTotal.add(fee);
        BigDecimal credit = BigDecimal.ZERO;
        if (customer != null && customer.getCreditBalance() != null
                && customer.getCreditBalance().signum() > 0 && gross.signum() > 0) {
            credit = customer.getCreditBalance().min(gross);
        }
        return new Price(listSubtotal, discountAmount, discountLabel, batchDiscount,
                batchLabel, fee, giftLabel, credit, gross.subtract(credit), specialUnitPrices, appliedCode);
    }

    private static boolean discountable(Line line) {
        return line.item() == null || line.item().getCategory() == null || line.item().getCategory().isDiscountable();
    }
}