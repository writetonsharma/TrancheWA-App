package com.tranche.bakery.flow.actions;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.tranche.bakery.alert.AlertService;
import com.tranche.bakery.conversation.WhatsappConversation;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.flow.ActionContext;
import com.tranche.bakery.payment.RazorpayService;
import com.tranche.bakery.subscription.Subscription;
import com.tranche.bakery.subscription.SubscriptionRepository;
import com.tranche.bakery.subscription.SubscriptionStatus;
import com.tranche.bakery.whatsapp.WhatsAppClient;

class SubSaveScreenshotActionTest {
    private static final String PHONE = "919999900001";

    private final SubscriptionRepository subs = mock(SubscriptionRepository.class);
    private final WhatsAppClient whatsApp = mock(WhatsAppClient.class);
    private final AlertService alerts = mock(AlertService.class);
    private final RazorpayService razorpay = mock(RazorpayService.class);
    private final SubSaveScreenshotAction action = new SubSaveScreenshotAction(subs, whatsApp, alerts, razorpay);
    private final Subscription sub = new Subscription();
    private ActionContext ctx;

    @BeforeEach
    void setUp() {
        sub.setPlanName("Weekly Loaf");
        sub.setUpfrontAmount(new BigDecimal("1285"));
        when(subs.findById(7L)).thenReturn(Optional.of(sub));
        Customer customer = new Customer();
        customer.setPhone(PHONE);
        WhatsappConversation conversation = new WhatsappConversation();
        conversation.setContext(new HashMap<>(java.util.Map.of("subId", "7")));
        ctx = ActionContext.builder().customer(customer).conversation(conversation).build();
    }

    @Test
    void gatewayPaidSubscription_noVerifyAlert() {
        when(razorpay.isGatewayMode()).thenReturn(true);
        sub.setStatus(SubscriptionStatus.ACTIVE);
        action.execute(ctx);
        verify(alerts, never()).raise(anyString(), anyString(), isNull(), anyString());
        verify(whatsApp).sendText(eq(PHONE), contains("subscription is confirmed"));
    }

    @Test
    void gatewayUnpaidSubscription_resendsLinkWithoutAlert() {
        when(razorpay.isGatewayMode()).thenReturn(true);
        sub.setGatewayLinkUrl("https://rzp.io/i/abc");
        action.execute(ctx);
        verify(alerts, never()).raise(anyString(), anyString(), isNull(), anyString());
        verify(whatsApp).sendText(eq(PHONE), contains("https://rzp.io/i/abc"));
    }

    @Test
    void qrMode_stillAlertsForManualVerification() {
        action.execute(ctx);
        verify(alerts).raise(eq("SUBSCRIPTION_PAYMENT"), anyString(), isNull(), eq(PHONE));
    }
}
