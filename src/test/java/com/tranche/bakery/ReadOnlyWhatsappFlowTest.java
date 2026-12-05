package com.tranche.bakery;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderStatus;
import com.tranche.bakery.subscription.SubscriptionRepository;

@TestPropertySource(properties = "bakery.whatsapp.ordering.enabled=false")
class ReadOnlyWhatsappFlowTest extends FlowScenarioBase {

    @Autowired SubscriptionRepository subscriptionRepository;

    private static final String MOVED = "moved ordering to our website";

    @Test
    void orderButtonRepliesWithWebsiteLink() {
        send("hi");
        assertState("MAIN_MENU");
        assertThat(sentButtonTitles).contains("Order online", "Message Us", "Status & info");

        send("order");

        assertThat(sentTexts).anyMatch(t -> t.contains(MOVED) && t.contains("https://tranchebakery.in/breads.html"));
        assertState("IDLE");
        assertThat(orderRepository.findAll()).isEmpty();
    }

    @Test
    void customerMidWayThroughAChatOrderIsSentToTheWebsite() {
        Order draft = new Order();
        draft.setCustomer(customer);
        draft.setStatus(OrderStatus.DRAFT);
        draft = orderRepository.save(draft);
        conversation.setState("ORDER_SELECT_ITEM");
        conversation = conversationRepository.save(conversation);

        send("1");

        assertThat(sentTexts).anyMatch(t -> t.contains(MOVED));
        assertState("IDLE");
        assertThat(orderRepository.findById(draft.getId()).orElseThrow().getStatus()).isNotEqualTo(OrderStatus.DRAFT);
    }

    @Test
    void subscribeRenewAndOrderNowNeverStartAChatOrder() {
        for (String input : new String[] {"subscribe", "renew", "renew_yes", "renew_change", "order_now"}) {
            sentTexts.clear();
            send(input);
            assertThat(sentTexts).as(input).anyMatch(t -> t.contains(MOVED) && t.contains("subscribe.html"));
            assertState("IDLE");
        }
        assertThat(subscriptionRepository.findAllByCustomerIdOrderByCreatedAtDesc(customer.getId())).isEmpty();
        assertThat(orderRepository.findAll()).isEmpty();
    }

    @Test
    void newCustomerIsNotAskedForTheirNameInChat() {
        customer.setName(null);
        customer = customerRepository.save(customer);

        send("hi");

        assertState("MAIN_MENU");
    }

    @Test
    void sharingALocationAnytimeSavesTheDeliveryPin() {
        sendLocation("28.500000", "77.200000");

        var saved = customerRepository.findById(customer.getId()).orElseThrow();
        assertThat(saved.getLocationLat()).isEqualByComparingTo(new BigDecimal("28.500000"));
        assertThat(saved.getLocationLng()).isEqualByComparingTo(new BigDecimal("77.200000"));
        assertThat(sentTexts).anyMatch(t -> t.contains("delivery pin is saved"));
    }

    @Test
    void orderStatusStillWorks() {
        send("hi");
        send("info");
        send("order_status");

        assertThat(sentTexts).anyMatch(t -> t.contains("don't have any active orders"));
    }
}
