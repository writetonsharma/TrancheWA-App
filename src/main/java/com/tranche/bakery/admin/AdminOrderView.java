package com.tranche.bakery.admin;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderChannel;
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
        boolean subscription,
        String savedPinUrl
) {
    public static AdminOrderView of(Order order, List<OrderItem> items, Payment payment) {
        String mapsUrl = null;
        String savedPinUrl = null;
        // WEB checkout addresses are independent of the customer's WhatsApp default pin.
        boolean useCustomerLocation = order.getChannel() != OrderChannel.WEB;
        var lat = order.getLocationLat() != null ? order.getLocationLat()
            : useCustomerLocation ? order.getCustomer().getLocationLat() : null;
        var lng = order.getLocationLng() != null ? order.getLocationLng()
            : useCustomerLocation ? order.getCustomer().getLocationLng() : null;
        if (lat != null && lng != null) {
            mapsUrl = "https://maps.google.com/?q=" + lat + "," + lng;
        } else if (!useCustomerLocation && order.getLocationLat() == null && order.getLocationLng() == null) {
            // Offered separately so admin can check it matches the web address.
            savedPinUrl = mapsUrl(order.getCustomer());
        }

        boolean subscription = order.getSubscriptionId() != null;
        String summary = (subscription ? "🗓️ [Subscription] " : "") + items.stream()
                .map(i -> i.getMenuItem().getName() + " × " + i.getQuantity()
                        + (i.getNote() != null ? " (" + i.getNote() + ")" : ""))
                .collect(Collectors.joining(", "));

        return new AdminOrderView(order, items, payment, mapsUrl, summary, subscription, savedPinUrl);
    }

    public static String mapsUrl(Customer customer) {
        if (customer == null || customer.getLocationLat() == null || customer.getLocationLng() == null) {
            return null;
        }
        return "https://maps.google.com/?q=" + customer.getLocationLat() + "," + customer.getLocationLng();
    }
}
