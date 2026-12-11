package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderChannel;

class AdminOrderViewTest {

    @Test
    void orderAtADifferentAddressDoesNotUseCustomerPin() {
        Order web = order(OrderChannel.WEB);
        web.getCustomer().setDeliveryAddress("Hno 1, Sector 45");
        web.setDeliveryAddress("Office, Cyber City");
        assertThat(view(web).mapsUrl()).isNull();
    }

    @Test
    void orderAtTheSavedAddressUsesCustomerPinOnAnyChannel() {
        for (OrderChannel channel : OrderChannel.values()) {
            Order order = order(channel);
            order.getCustomer().setDeliveryAddress("Hno 1, Sector 45");
            order.setDeliveryAddress("  hno 1,\nSECTOR 45 ");
            assertThat(view(order).mapsUrl()).isEqualTo("https://maps.google.com/?q=28.450000,77.100000");
        }
    }

    @Test
    void orderWithoutAnyPinHasNoLocation() {
        Order web = order(OrderChannel.WEB);
        web.getCustomer().setLocationLat(null);
        web.getCustomer().setLocationLng(null);
        assertThat(view(web).mapsUrl()).isNull();
    }

    @Test
    void partialWebPinDoesNotCombineWithCustomerCoordinates() {
        Order web = order(OrderChannel.WEB);
        web.setLocationLat(new BigDecimal("28.500000"));
        assertThat(view(web).mapsUrl()).isNull();
        web.setLocationLat(null);
        web.setLocationLng(new BigDecimal("77.200000"));
        assertThat(view(web).mapsUrl()).isNull();
    }

    @Test
    void webOrderWithItsOwnCompletePinUsesThatPin() {
        Order web = order(OrderChannel.WEB);
        web.setLocationLat(new BigDecimal("28.500000"));
        web.setLocationLng(new BigDecimal("77.200000"));
        assertThat(view(web).mapsUrl()).isEqualTo("https://maps.google.com/?q=28.500000,77.200000");
    }

    @Test
    void whatsappFallbackAndOrderPinPrecedenceAreUnchanged() {
        Order legacy = order(OrderChannel.WHATSAPP);
        assertThat(view(legacy).mapsUrl()).isEqualTo("https://maps.google.com/?q=28.450000,77.100000");
        legacy.setLocationLat(new BigDecimal("28.500000"));
        legacy.setLocationLng(new BigDecimal("77.200000"));
        assertThat(view(legacy).mapsUrl()).isEqualTo("https://maps.google.com/?q=28.500000,77.200000");
    }

    @Test
    void freeGiftIsListedWithTheItems() {
        Order order = order(OrderChannel.WEB);
        order.setGiftLabel("Complimentary roll");
        assertThat(view(order).itemsSummary()).endsWith("FREE: Complimentary roll \u00d7 1");
        order.setGiftLabel(" ");
        assertThat(view(order).itemsSummary()).doesNotContain("FREE");
    }

    private static AdminOrderView view(Order order) {
        return AdminOrderView.of(order, List.of(), null);
    }

    private static Order order(OrderChannel channel) {
        Customer customer = new Customer();
        customer.setLocationLat(new BigDecimal("28.450000"));
        customer.setLocationLng(new BigDecimal("77.100000"));
        Order order = new Order();
        order.setChannel(channel);
        order.setCustomer(customer);
        return order;
    }
}