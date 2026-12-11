package com.tranche.bakery.admin;

import com.tranche.bakery.customer.Addresses;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderItem;
import com.tranche.bakery.payment.Payment;

import java.util.List;
import java.util.stream.Collectors;

public record AdminOrderView(
        Order order,
        List<OrderItem> items,
        Payment payment,
        String mapsUrl,
        String itemsSummary,
        boolean subscription
) {
    public static AdminOrderView of(Order order, List<OrderItem> items, Payment payment) {
        String mapsUrl = null;
        Customer customer = order.getCustomer();
        boolean ownPin = order.getLocationLat() != null || order.getLocationLng() != null;
        // The customer's pin belongs to their saved address, so only reuse it for that address.
        boolean customerPin = !ownPin && customer != null && (order.getDeliveryAddress() == null
                || Addresses.same(order.getDeliveryAddress(), customer.getDeliveryAddress()));
        var lat = ownPin ? order.getLocationLat() : customerPin ? customer.getLocationLat() : null;
        var lng = ownPin ? order.getLocationLng() : customerPin ? customer.getLocationLng() : null;
        if (lat != null && lng != null) {
            mapsUrl = "https://maps.google.com/?q=" + lat + "," + lng;
        }

        boolean subscription = order.getSubscriptionId() != null;
        String summary = (subscription ? "🗓️ [Subscription] " : "") + items.stream()
                .map(i -> i.getMenuItem().getName() + " × " + i.getQuantity()
                        + (i.getNote() != null ? " (" + i.getNote() + ")" : ""))
                .collect(Collectors.joining(", "));
        if (order.getGiftLabel() != null && !order.getGiftLabel().isBlank()) {
            summary += " + \uD83C\uDF81 FREE: " + order.getGiftLabel().trim() + " \u00d7 1";
        }

        return new AdminOrderView(order, items, payment, mapsUrl, summary, subscription);
    }

    public static String mapsUrl(Customer customer) {
        if (customer == null || customer.getLocationLat() == null || customer.getLocationLng() == null) {
            return null;
        }
        return "https://maps.google.com/?q=" + customer.getLocationLat() + "," + customer.getLocationLng();
    }
}
