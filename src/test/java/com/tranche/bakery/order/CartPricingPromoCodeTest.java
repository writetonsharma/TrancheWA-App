package com.tranche.bakery.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.tranche.bakery.menu.MenuCategory;
import com.tranche.bakery.menu.MenuItem;
import com.tranche.bakery.offer.BatchDiscountService;
import com.tranche.bakery.offer.PromoResult;
import com.tranche.bakery.offer.PromotionEngine;

/** A promo code never stacks: the customer pays the lower of their usual price and the code price. */
class CartPricingPromoCodeTest {

    private final PromotionEngine engine = mock(PromotionEngine.class);
    private CartPricingService pricing;

    @BeforeEach
    void setUp() {
        pricing = new CartPricingService(engine, mock(BatchDiscountService.class), mock(OrderRepository.class));
        ReflectionTestUtils.setField(pricing, "deliveryCharge", new BigDecimal("65"));
        thresholds("250", "50");
    }

    /**
     * Live offers: free delivery from freeOver, "Free sweet roll" from giftOver (both on the items total).
     * Mirrors the engine's step-up: an offer-won free delivery replaces the roll.
     */
    private void thresholds(String freeOver, String giftOver) {
        doAnswer(inv -> {
            BigDecimal total = inv.getArgument(0);
            boolean customerFree = inv.getArgument(1);
            boolean offerFree = !customerFree && total.compareTo(new BigDecimal(freeOver)) >= 0;
            boolean gift = !offerFree && !(boolean) inv.getArgument(2) && total.compareTo(new BigDecimal(giftOver)) >= 0;
            return new PromotionEngine.Perks(customerFree || offerFree, offerFree ? "Free delivery" : null,
                    gift ? "Free sweet roll" : null);
        }).when(engine).perks(any(), anyBoolean(), anyBoolean());
    }

    private static CartPricingService.Line line(String price, boolean discountable) {
        MenuCategory category = new MenuCategory();
        category.setDiscountable(discountable);
        MenuItem item = new MenuItem();
        item.setId(1L);
        item.setName("Loaf");
        item.setPrice(new BigDecimal(price));
        item.setCategory(category);
        return new CartPricingService.Line(item, 1, new BigDecimal(price));
    }

    private void usualPrice(String itemsTotal, String discount, String label, boolean freeDelivery) {
        when(engine.evaluate(any())).thenReturn(new PromoResult(new BigDecimal(itemsTotal), new BigDecimal(discount),
                label, freeDelivery, null, "Free sweet roll", List.of()));
    }

    private static CartPricingService.CodeDiscount code(String percent) {
        return new CartPricingService.CodeDiscount("INSTA10", new BigDecimal(percent));
    }

    @Test
    void biggerCodeReplacesUsualDiscountWithoutStacking() {
        usualPrice("80", "20", "Launch 20% off", false);
        var price = pricing.price(List.of(line("100", true)), null, null, null, code("25.00"));
        assertThat(price.discountAmount()).isEqualByComparingTo("25");
        assertThat(price.discountLabel()).isEqualTo("INSTA10 (25% off)");
        assertThat(price.totalAmount()).isEqualByComparingTo("140"); // 75 + 65 delivery
        assertThat(price.promoCode()).isEqualTo("INSTA10");
        assertThat(price.giftLabel()).isEqualTo("Free sweet roll");
        assertThat(price.batchDiscountAmount()).isEqualByComparingTo("0");
    }

    @Test
    void smallerOrEqualCodeKeepsTheUsualPrice() {
        usualPrice("80", "20", "Launch 20% off", false);
        for (String percent : List.of("10", "20")) {
            var price = pricing.price(List.of(line("100", true)), null, null, null, code(percent));
            assertThat(price.discountAmount()).isEqualByComparingTo("20");
            assertThat(price.discountLabel()).isEqualTo("Launch 20% off");
            assertThat(price.totalAmount()).isEqualByComparingTo("145");
            assertThat(price.promoCode()).isNull();
        }
    }

    @Test
    void codeSkipsFullPriceCategoriesAndKeepsFreeDelivery() {
        usualPrice("280", "20", "Launch 20% off", true);
        var price = pricing.price(List.of(line("100", true), line("200", false)), null, null, null, code("12.5"));
        // 12.5% of the 100 discountable only = 13 (half-up), less than the usual 20: usual price stays.
        assertThat(price.promoCode()).isNull();
        price = pricing.price(List.of(line("100", true), line("200", false)), null, null, null, code("30"));
        assertThat(price.discountAmount()).isEqualByComparingTo("30");
        assertThat(price.discountLabel()).isEqualTo("INSTA10 (30% off)");
        assertThat(price.deliveryCharge()).isEqualByComparingTo("0");
        assertThat(price.totalAmount()).isEqualByComparingTo("270");
    }

    @Test
    void codeRechecksFreeDeliveryAndGiftOnTheCodePrice() {
        thresholds("300", "200");
        usualPrice("320", "80", "Launch 20% off", true);
        var price = pricing.price(List.of(line("400", true)), null, null, null, code("30"));
        assertThat(price.promoCode()).isEqualTo("INSTA10");
        assertThat(price.deliveryCharge()).isEqualByComparingTo("65"); // 280 is below the 300 threshold
        assertThat(price.giftLabel()).isEqualTo("Free sweet roll"); // but clears the 200 gift
        assertThat(price.totalAmount()).isEqualByComparingTo("345");

        usualPrice("400", "100", "Launch 20% off", true);
        price = pricing.price(List.of(line("500", true)), null, null, null, code("30"));
        assertThat(price.deliveryCharge()).isEqualByComparingTo("0"); // 350 still clears it
        assertThat(price.giftLabel()).isNull(); // free delivery replaces the roll
        assertThat(price.totalAmount()).isEqualByComparingTo("350");
    }

    @Test
    void codeOnAllFullPriceBasketNeverApplies() {
        usualPrice("200", "0", null, false);
        var price = pricing.price(List.of(line("200", false)), null, null, null, code("50"));
        assertThat(price.promoCode()).isNull();
        assertThat(price.totalAmount()).isEqualByComparingTo("265");
    }

    @Test
    void fullPriceCodeAlsoDiscountsFullPriceCategories() {
        usualPrice("200", "0", null, false);
        var christmas = new CartPricingService.CodeDiscount("XMAS10", new BigDecimal("10"), true);
        var price = pricing.price(List.of(line("200", false)), null, null, null, christmas);
        assertThat(price.promoCode()).isEqualTo("XMAS10");
        assertThat(price.discountAmount()).isEqualByComparingTo("20");
        assertThat(price.totalAmount()).isEqualByComparingTo("245"); // 180 + 65 delivery

        usualPrice("290", "10", "Launch 10% off", false);
        price = pricing.price(List.of(line("100", true), line("200", false)), null, null, null, christmas);
        assertThat(price.discountAmount()).isEqualByComparingTo("30"); // 10% of the whole 300
        assertThat(price.totalAmount()).isEqualByComparingTo("270"); // 270 clears free delivery at 250
    }

    @Test
    void noCodeMatchesTheFourArgumentPrice() {
        usualPrice("80", "20", "Launch 20% off", false);
        assertThat(pricing.price(List.of(line("100", true)), null, null, null, null))
                .isEqualTo(pricing.price(List.of(line("100", true)), null, null, null));
    }
}
