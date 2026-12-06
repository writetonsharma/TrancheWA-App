package com.tranche.bakery;

import com.tranche.bakery.menu.MenuCategory;
import com.tranche.bakery.menu.MenuItem;
import com.tranche.bakery.order.DeliveryRules;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderItemRepository;
import com.tranche.bakery.order.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Christmas Specials are website-only and full price: never listed or orderable on WhatsApp. */
class ChristmasSpecialsFlowTest extends FlowScenarioBase {

    @Autowired OrderService orderService;
    @Autowired OrderItemRepository orderItemRepository;
    @Autowired DeliveryRules deliveryRules;

    @Test
    void christmasCategory_isWebsiteOnly_andFullPrice() {
        MenuCategory christmas = categoryRepository.findByName("Christmas Specials").orElseThrow();
        assertThat(christmas.isActive()).isTrue();
        assertThat(christmas.isRetailVisible()).isTrue();
        assertThat(christmas.isChatOrderable()).isFalse();
        assertThat(christmas.isDiscountable()).isFalse();
        assertThat(itemRepository.findAllByCategoryAndActiveTrueOrderByDisplayOrderAsc(christmas))
                .extracting(MenuItem::getName)
                .containsExactly("Christmas Plum Cake (Rum-Soaked)", "Christmas Plum Cake (Rum-Soaked, Large)",
                        "Christmas Plum Cake (Alcohol-Free)", "Christmas Plum Cake (Alcohol-Free, Large)",
                        "Orange & Cranberry Tea Cake", "Dark Chocolate Babka Loaf",
                        "Cranberry & White Chocolate Cookies", "Cranberry & Almond Biscotti");
    }

    @Test
    void christmasItems_areHiddenFromTheBot_andCannotBeAddedThroughIt() {
        MenuCategory christmas = categoryRepository.findByName("Christmas Specials").orElseThrow();
        send("hi");
        send("order"); send("one_time");
        send(nextDeliveryDate());
        assertThat(sentListRows).doesNotContain("Christmas Specials");

        send(christmas.getId().toString());
        assertThat(sentListRows).doesNotContain("Plum Cake (Rum)", "Christmas Plum Cake (Rum-Soaked)");

        MenuItem plum = itemRepository.findFirstByNameAndActiveTrue("Christmas Plum Cake (Rum-Soaked)").orElseThrow();
        Order draft = orderService.getOrCreateDraft(customer, conversation);
        assertThatThrownBy(() -> orderService.addItem(draft, plum.getId(), 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reorder_skipsWebsiteOnlyItemsFromTheLastOrder() {
        MenuItem plum = itemRepository.findFirstByNameAndActiveTrue("Christmas Plum Cake (Rum-Soaked)").orElseThrow();
        MenuItem loaf = itemRepository.findFirstByNameAndActiveTrue("Milk & Butter Loaf").orElseThrow();
        Long lastOrderId = jdbcTemplate.queryForObject(
                "INSERT INTO orders (customer_id, status, fulfillment_type, delivery_charge) "
                        + "VALUES (?, 'COMPLETED', 'DELIVERY', 0) RETURNING id",
                Long.class, customer.getId());
        for (MenuItem item : new MenuItem[] {plum, loaf}) {
            jdbcTemplate.update("INSERT INTO order_items (order_id, menu_item_id, quantity, unit_price, subtotal) "
                    + "VALUES (?, ?, 1, 0, 0)", lastOrderId, item.getId());
        }

        send("hi");
        send("order"); send("one_time");
        assertState("ORDER_SUGGEST_REORDER");
        assertThat(sentButtonBodies).anyMatch(b -> b.contains("Milk & Butter Loaf"));
        assertThat(sentButtonBodies).noneMatch(b -> b.contains("Plum Cake"));

        send("reorder");
        Long draftId = Long.valueOf(conversation.getContext().get("orderId").toString());
        assertThat(orderItemRepository.findAllByOrderId(draftId))
                .extracting(i -> i.getMenuItem().getId())
                .containsExactly(loaf.getId());
    }

    @Test
    void babkaLoaf_deliversEveryBakingDay_unlikeTheWeekendBabkaBuns() {
        LocalDate monday = LocalDate.now().plusDays(14).with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        assertThat(deliveryRules.itemDeliverableOn("Dark Chocolate Babka Loaf", monday, false)).isTrue();
        assertThat(deliveryRules.itemDeliverableOn("Chocolate Babka Buns", monday, false)).isFalse();
        assertThat(deliveryRules.itemDeliverableOn("Dark Chocolate Babka Loaf", monday.plusDays(2), false)).isFalse();
    }

    @Test
    void plumCakes_needAnExtraDay_soTheWholeCartMovesOut() {
        LocalDate soonest = deliveryRules.earliestDate(new DeliveryRules.CartFlags(false, false, 1, false));
        for (String plum : List.of("Christmas Plum Cake (Rum-Soaked)", "Christmas Plum Cake (Alcohol-Free, Large)")) {
            assertThat(deliveryRules.itemDeliverableOn(plum, soonest, true)).as(plum).isFalse();
            assertThat(deliveryRules.itemDeliverableOn(plum, soonest.plusDays(1), true) || soonest.plusDays(1).getDayOfWeek() == DayOfWeek.WEDNESDAY)
                    .as(plum).isTrue();
        }
        assertThat(deliveryRules.itemDeliverableOn("Orange & Cranberry Tea Cake", soonest, true)
                || soonest.getDayOfWeek() == DayOfWeek.WEDNESDAY).isTrue();
    }
}
