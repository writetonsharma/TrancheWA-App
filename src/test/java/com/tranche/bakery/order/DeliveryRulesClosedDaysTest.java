package com.tranche.bakery.order;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DeliveryRulesClosedDaysTest {

    private static final DeliveryRules.CartFlags PLAIN = new DeliveryRules.CartFlags(false, false, 1, false);
    private static final LocalDate WEDNESDAY = LocalDate.now().with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY));

    private final DeliveryRules rules = new DeliveryRules(mock(OrderItemRepository.class));

    @Test
    void noClosedDaysMeansEveryDayIsDeliverable() {
        rules.setClosedDays("");
        for (int i = 0; i < 7; i++) {
            assertThat(rules.isDeliverableDay(WEDNESDAY.plusDays(i), PLAIN)).isTrue();
        }
    }

    @Test
    void configuredClosedDaysAreSkipped() {
        rules.setClosedDays(" wednesday , MONDAY ");
        assertThat(rules.isDeliverableDay(WEDNESDAY, PLAIN)).isFalse();
        assertThat(rules.isDeliverableDay(WEDNESDAY.with(TemporalAdjusters.next(DayOfWeek.MONDAY)), PLAIN)).isFalse();
        assertThat(rules.isDeliverableDay(WEDNESDAY.plusDays(1), PLAIN)).isTrue();
    }
}
