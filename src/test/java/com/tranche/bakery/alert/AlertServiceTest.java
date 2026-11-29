package com.tranche.bakery.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.whatsapp.WhatsAppClient;

class AlertServiceTest {
    private final AlertRepository alerts = mock(AlertRepository.class);
    private final WhatsAppClient whatsApp = mock(WhatsAppClient.class);
    private final TelegramNotifier telegram = mock(TelegramNotifier.class);
    private final CustomerRepository customers = mock(CustomerRepository.class);
    private final AlertService service = new AlertService(alerts, whatsApp, telegram, customers, Runnable::run);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "adminPhone", "9811843373");
        ReflectionTestUtils.setField(service, "adminTemplate", "admin_alert");
    }

    private void adminLastMessaged(LocalDateTime at) {
        Customer admin = new Customer();
        admin.setLastInboundAt(at);
        when(customers.findByPhone("919811843373")).thenReturn(Optional.of(admin));
    }

    @Test
    void outsideWindow_usesTemplateWithFlatParams() {
        adminLastMessaged(LocalDateTime.now().minusDays(3));
        service.raise("ORDER_PAID", "New order\n\nTotal: ₹785", 42L, "919999900001");
        verify(whatsApp).sendTemplate("9811843373", "admin_alert",
                List.of("Order paid", "New order · Total: ₹785 · Order ID: 42 · Customer: 919999900001"));
        verify(whatsApp, never()).sendText(anyString(), anyString());
    }

    @Test
    void neverMessagedBot_usesTemplate() {
        when(customers.findByPhone(anyString())).thenReturn(Optional.empty());
        service.raise("SUBSCRIPTION_PAID", "Plan: Weekly");
        verify(whatsApp).sendTemplate(eq("9811843373"), eq("admin_alert"), eq(List.of("Subscription paid", "Plan: Weekly")));
    }

    @Test
    void insideWindow_staysFreeForm() {
        adminLastMessaged(LocalDateTime.now().minusHours(2));
        service.raise("ORDER_PAID", "New order");
        verify(whatsApp).sendText(eq("9811843373"), anyString());
        verify(whatsApp, never()).sendTemplate(anyString(), anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void noTemplateConfigured_staysFreeForm() {
        ReflectionTestUtils.setField(service, "adminTemplate", "");
        service.raise("ORDER_PAID", "New order");
        verify(whatsApp).sendText(eq("9811843373"), anyString());
    }

    @Test
    void raiseSavesBeforeAndWithoutWaitingForSends() {
        List<Runnable> queued = new ArrayList<>();
        AlertService deferred = new AlertService(alerts, whatsApp, telegram, customers, queued::add);
        ReflectionTestUtils.setField(deferred, "adminPhone", "9811843373");

        deferred.raise("ORDER_PAID", "New order");

        verify(alerts).save(any(Alert.class));
        verifyNoInteractions(telegram, whatsApp);
        assertThat(queued).hasSize(1);
        queued.get(0).run();
        verify(telegram).send(anyString());
        verify(whatsApp).sendText(eq("9811843373"), anyString());
    }

    @Test
    void templateParamIsBoundedAndSingleLine() {
        String param = AlertService.templateParam("a\tb     c\r\n" + "x".repeat(800));
        assertThat(param).doesNotContain("\n", "\t", "    ").hasSize(700).endsWith("...");
        assertThat(AlertService.templateParam("  \n ")).isEqualTo("-");
    }
}
