package com.tranche.bakery.whatsapp;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.receipt.ReceiptService;

/** Unit tests for the window-based free-form vs Utility-template routing, with a mocked client. */
class CustomerNotifierTest {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEEE, d MMMM");
    private static final LocalDate DELIVERY = LocalDate.of(2026, 8, 30);
    private final String expectedDate = DELIVERY.format(DATE_FMT);

    private static final LocalDateTime IN_WINDOW = LocalDateTime.now();
    private static final LocalDateTime OUT_OF_WINDOW = LocalDateTime.now().minusHours(30);

    private Order order(String name, String phone, String ref, LocalDateTime lastInbound) {
        Customer c = new Customer();
        c.setName(name);
        c.setPhone(phone);
        c.setLastInboundAt(lastInbound);
        Order o = new Order();
        o.setId(1L);
        o.setOrderNumber(ref);
        o.setDeliveryDate(DELIVERY);
        o.setCustomer(c);
        return o;
    }

    @Test
    void inBaking_inWindow_sendsFreeFormOnly() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);

        new CustomerNotifier(client, receipt).orderInBaking(order("Naveen Sharma", "9199", "TRB-1", IN_WINDOW));

        verify(client).sendText(eq("9199"), contains("in the oven"));
        verify(client, never()).sendTemplate(any(), any(), any());
    }

    @Test
    void inBaking_outOfWindow_sendsTemplate() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);

        new CustomerNotifier(client, receipt).orderInBaking(order("Naveen Sharma", "9199", "TRB-1", OUT_OF_WINDOW));

        verify(client).sendTemplate("9199", "order_in_baking", List.of("Naveen", "TRB-1", expectedDate));
        verify(client, never()).sendText(any(), any());
    }

    @Test
    void outForDelivery_outOfWindow_sendsTemplate() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);

        new CustomerNotifier(client, receipt).orderOutForDelivery(order("Naveen", "9199", "TRB-1", OUT_OF_WINDOW));

        verify(client).sendTemplate("9199", "order_out_for_delivery", List.of("Naveen", "TRB-1"));
        verify(client, never()).sendText(any(), any());
    }

    @Test
    void confirmed_outOfWindow_sendsTemplateCarryingTheReceipt() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);
        when(receipt.prepare(any(), any())).thenReturn(new ReceiptService.ReceiptMedia("MID", "r.pdf"));

        new CustomerNotifier(client, receipt).orderConfirmed(order("Naveen", "9199", "TRB-1", OUT_OF_WINDOW));

        verify(client).sendTemplateWithDocument("9199", "order_confirmation", "MID", "r.pdf",
                List.of("Naveen", "TRB-1", expectedDate));
        verify(client, never()).sendText(any(), any());
        verify(client, never()).sendDocument(any(), any(), any(), any());
    }

    @Test
    void confirmed_inWindow_sendsReceiptDocThenFreeFormText() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);
        when(receipt.prepare(any(), any())).thenReturn(new ReceiptService.ReceiptMedia("MID", "r.pdf"));

        new CustomerNotifier(client, receipt).orderConfirmed(order("Naveen", "9199", "TRB-1", IN_WINDOW));

        verify(client).sendDocument(eq("9199"), eq("MID"), eq("r.pdf"), any());
        verify(client).sendText(eq("9199"), contains("order confirmed"));
        verify(client, never()).sendTemplateWithDocument(any(), any(), any(), any(), any());
    }

    private static final byte[] PDF = {1, 2, 3};

    @Test
    void invoice_outOfWindow_sendsInvoiceTemplateCarryingThePdfAndLink() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        when(client.uploadMedia(PDF, "i.pdf", "application/pdf")).thenReturn("MID");
        when(client.sendTemplateWithDocument(any(), any(), any(), any(), any())).thenReturn(SendOutcome.SENT);

        SendOutcome outcome = new CustomerNotifier(client, mock(ReceiptService.class)).invoiceWithPaymentLink(
                order("Naveen Sharma", "9199", null, OUT_OF_WINDOW), "TRB-INV-1", "1,600", "https://rzp.io/i/x",
                PDF, "i.pdf");

        assertThat(outcome).isEqualTo(SendOutcome.SENT);
        verify(client).sendTemplateWithDocument("9199", "commercial_invoice", "MID", "i.pdf",
                List.of("Naveen", "TRB-INV-1", "1,600", expectedDate, "https://rzp.io/i/x"));
        verify(client, never()).sendTemplate(any(), any(), any());
        verify(client, never()).sendText(any(), any());
    }

    @Test
    void invoice_outOfWindow_fallsBackToLinkTemplateWhenInvoiceTemplateFails() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        when(client.uploadMedia(any(), any(), any())).thenReturn("MID");
        when(client.sendTemplateWithDocument(any(), any(), any(), any(), any())).thenReturn(SendOutcome.FAILED);
        when(client.sendTemplate(any(), any(), any())).thenReturn(SendOutcome.SENT);

        SendOutcome outcome = new CustomerNotifier(client, mock(ReceiptService.class)).invoiceWithPaymentLink(
                order("Naveen Sharma", "9199", null, OUT_OF_WINDOW), "TRB-INV-1", "1,600", "https://rzp.io/i/x",
                PDF, "i.pdf");

        assertThat(outcome).isEqualTo(SendOutcome.SENT);
        verify(client).sendTemplate("9199", "order_payment_link",
                List.of("Naveen", "TRB-INV-1", "1,600", expectedDate, "https://rzp.io/i/x"));
    }

    @Test
    void invoice_inWindow_sendsPdfThenLink_andFallsBackToTemplateIfWindowClosed() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        when(client.uploadMedia(any(), any(), any())).thenReturn("MID");
        when(client.sendText(any(), any())).thenReturn(SendOutcome.SENT);
        CustomerNotifier notifier = new CustomerNotifier(client, mock(ReceiptService.class));
        Order order = order("Naveen", "9199", null, IN_WINDOW);

        assertThat(notifier.invoiceWithPaymentLink(order, "TRB-INV-1", "950", "https://rzp.io/i/x", PDF, "i.pdf"))
                .isEqualTo(SendOutcome.SENT);
        verify(client).sendDocument(eq("9199"), eq("MID"), eq("i.pdf"), contains("TRB-INV-1"));
        verify(client).sendText(eq("9199"), contains("https://rzp.io/i/x"));
        verify(client, never()).sendTemplate(any(), any(), any());

        when(client.sendText(any(), any())).thenReturn(SendOutcome.WINDOW_CLOSED);
        when(client.sendTemplateWithDocument(any(), any(), any(), any(), any())).thenReturn(SendOutcome.SENT);
        assertThat(notifier.invoiceWithPaymentLink(order, "TRB-INV-1", "950", "https://rzp.io/i/x", PDF, "i.pdf"))
                .isEqualTo(SendOutcome.SENT);
        verify(client).sendTemplateWithDocument(eq("9199"), eq("commercial_invoice"), eq("MID"), eq("i.pdf"), any());
    }

    @Test
    void delivered_withoutFeedbackQuestion_sendsPlainMessageOrPlainTemplate() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        CustomerNotifier notifier = new CustomerNotifier(client, mock(ReceiptService.class));

        notifier.orderDelivered(order("Naveen", "9199", "TRB-1", IN_WINDOW), false);
        verify(client).sendText(eq("9199"), contains("has been delivered"));

        when(client.sendTemplate(any(), any(), any())).thenReturn(SendOutcome.SENT);
        notifier.orderDelivered(order("Naveen", "9199", "TRB-1", OUT_OF_WINDOW), false);
        verify(client).sendTemplate("9199", "order_delivered_plain", List.of("Naveen", "TRB-1"));
        verify(client, never()).sendTemplate(eq("9199"), eq("order_delivered"), any());
        verify(client, never()).sendButtons(any(), any(), any());
        verify(client, never()).sendTemplateWithButtons(any(), any(), any(), any());
    }

    @Test
    void delivered_withoutFeedbackQuestion_fallsBackUntilPlainTemplateIsApproved() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        when(client.sendTemplate(any(), eq("order_delivered_plain"), any())).thenReturn(SendOutcome.FAILED);

        new CustomerNotifier(client, mock(ReceiptService.class))
                .orderDelivered(order("Naveen", "9199", "TRB-1", OUT_OF_WINDOW), false);

        verify(client).sendTemplate("9199", "order_delivered", List.of("Naveen", "TRB-1"));
    }

    @Test
    void cancelled_outOfWindow_usesDefaultReasonWhenNoneGiven() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);

        new CustomerNotifier(client, receipt).orderCancelled(order("Naveen", "9199", "TRB-1", OUT_OF_WINDOW), null);

        verify(client).sendTemplate("9199", "order_cancelled",
                List.of("Naveen", "TRB-1", "Cancelled by the bakery."));
    }

    @Test
    void cancelled_inWindow_pointsQuestionsToTheBakeryNotTheBot() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        ReceiptService receipt = mock(ReceiptService.class);
        CustomerNotifier notifier = new CustomerNotifier(client, receipt);
        ReflectionTestUtils.setField(notifier, "supportPhone", "+91 87967 70308");

        notifier.orderCancelled(order("Naveen", "9199", "TRB-1", IN_WINDOW), null);

        verify(client).sendText(eq("9199"), contains("Message the bakery at https://wa.me/918796770308"));
        verify(client, never()).sendTemplate(any(), any(), any());
    }

    @Test
    void pinRequest_outOfWindow_sendsTemplateWithNotNowReplyAndFallsBackWithoutButtons() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        Customer customer = order("Naveen Sharma", "9199", "TRB-1", OUT_OF_WINDOW).getCustomer();
        when(client.sendTemplateWithButtons("9199", "delivery_pin_request", List.of("Naveen"), List.of("pin_skip")))
                .thenReturn(SendOutcome.FAILED);
        when(client.sendTemplate("9199", "delivery_pin_request", List.of("Naveen"))).thenReturn(SendOutcome.SENT);

        SendOutcome outcome = new CustomerNotifier(client, mock(ReceiptService.class)).pinRequest(customer, "prompt", List.of());

        assertThat(outcome).isEqualTo(SendOutcome.SENT);
        verify(client, never()).sendButtons(any(), any(), any());
    }

    @Test
    void creditAdded_outOfWindow_sendsTemplateWithAmountAndBalance() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        Customer customer = order("Naveen Sharma", "9199", "TRB-1", OUT_OF_WINDOW).getCustomer();

        new CustomerNotifier(client, mock(ReceiptService.class))
                .creditAdded(customer, new java.math.BigDecimal("65"), new java.math.BigDecimal("102.50"));

        verify(client).sendTemplate("9199", "account_credit_added", List.of("Naveen", "65", "102.50"));
        verify(client, never()).sendText(any(), any());
    }

    @Test
    void creditAdded_inWindow_sendsFreeForm() {
        WhatsAppClient client = mock(WhatsAppClient.class);
        Customer customer = order("Naveen", "9199", "TRB-1", IN_WINDOW).getCustomer();

        new CustomerNotifier(client, mock(ReceiptService.class))
                .creditAdded(customer, new java.math.BigDecimal("65.00"), new java.math.BigDecimal("65.00"));

        verify(client).sendText(eq("9199"), contains("added *\u20b965* to your Tranch\u00e9 account"));
        verify(client, never()).sendTemplate(any(), any(), any());
    }
}
