package com.tranche.bakery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.alert.AlertRepository;
import com.tranche.bakery.menu.MenuItem;
import com.tranche.bakery.order.CommercialOrderService;
import com.tranche.bakery.order.CommercialPaymentMethod;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderStatus;
import com.tranche.bakery.order.SellerProfileType;
import com.tranche.bakery.payment.PaymentRepository;
import com.tranche.bakery.payment.PaymentStatus;
import com.tranche.bakery.payment.RazorpayService;
import com.tranche.bakery.payment.RazorpayWebhookController;
import com.tranche.bakery.whatsapp.SendOutcome;

@AutoConfigureMockMvc
class CommercialPaymentLinkTest extends FlowScenarioBase {

    @Autowired MockMvc mvc;
    @Autowired CommercialOrderService commercialOrderService;
    @Autowired RazorpayWebhookController webhookController;
    @Autowired PaymentRepository paymentRepository;
    @Autowired AlertRepository alertRepository;

    @MockitoBean RazorpayService razorpayService;

    @BeforeEach
    void gateway() throws Exception {
        when(razorpayService.isConfigured()).thenReturn(true);
        when(razorpayService.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(razorpayService.createPaymentLink(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RazorpayService.PaymentLink("plink_COM1", "https://rzp.io/i/com1"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void createLink_tagsCommercialNotes_andIsReusedWhileOpen() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");

        assertThat(commercialOrderService.createPaymentLink(order.getId())).isEqualTo("https://rzp.io/i/com1");

        ArgumentCaptor<Map<String, String>> notes = ArgumentCaptor.forClass(Map.class);
        verify(razorpayService).createPaymentLink(argThat(a -> a.compareTo(new BigDecimal("1000")) == 0),
                anyString(), anyString(),
                eq("Test User"), eq("919000000001"), notes.capture(), any());
        assertThat(notes.getValue()).containsEntry("kind", "COMMERCIAL")
                .containsEntry("orderId", String.valueOf(order.getId()));
        var payment = paymentRepository.findByOrder(order).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getAmount()).isEqualByComparingTo("1000");
        assertThat(commercialOrderService.listCommercial().get(0).paymentLinkUrl()).isEqualTo("https://rzp.io/i/com1");

        when(razorpayService.fetchPaymentLink("plink_COM1"))
                .thenReturn(new RazorpayService.LinkState("created", null, null));
        assertThat(commercialOrderService.createPaymentLink(order.getId())).isEqualTo("https://rzp.io/i/com1");
        verify(razorpayService).createPaymentLink(any(), any(), any(), any(), any(), any(), any()); // still once
    }

    @Test
    void expiredLink_isReplaced() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());
        when(razorpayService.fetchPaymentLink("plink_COM1"))
                .thenReturn(new RazorpayService.LinkState("expired", null, null));
        when(razorpayService.createPaymentLink(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RazorpayService.PaymentLink("plink_COM2", "https://rzp.io/i/com2"));

        assertThat(commercialOrderService.createPaymentLink(order.getId())).isEqualTo("https://rzp.io/i/com2");
        assertThat(paymentRepository.findByOrder(order).orElseThrow().getGatewayLinkId()).isEqualTo("plink_COM2");
    }

    @Test
    void individualSellerInvoice_cannotGetARazorpayLink() {
        Order order = invoice(SellerProfileType.INDIVIDUAL, "950");
        assertThatThrownBy(() -> commercialOrderService.createPaymentLink(order.getId()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("UPI QR");
    }

    @Test
    void webhook_matchingPayment_confirmsInvoice_andAlertsAdmin() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        assertThat(webhook(order.getId(), 100000, "pay_C1", "plink_COM1").getStatusCode().value()).isEqualTo(200);

        Order paid = orderRepository.findById(order.getId()).orElseThrow();
        assertThat(paid.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(paid.getOrderNumber()).isNotNull();
        var payment = paymentRepository.findByOrder(paid).orElseThrow();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.GATEWAY_CAPTURED);
        assertThat(payment.getGatewayPaymentId()).isEqualTo("pay_C1");
        assertThat(alertRepository.findAll()).extracting(a -> a.getType()).containsExactly("COMMERCIAL_PAID");

        webhook(order.getId(), 100000, "pay_C1", "plink_COM1"); // retry
        assertThat(alertRepository.findAll()).hasSize(1);
    }

    @Test
    void webhook_wrongAmount_staysUnpaid_andRaisesMismatch() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        webhook(order.getId(), 50000, "pay_C2", "plink_COM1");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.INVOICED);
        assertThat(alertRepository.findAll()).extracting(a -> a.getType()).containsExactly("PAYMENT_AMOUNT_MISMATCH");
    }

    @Test
    void webhook_staleLink_isNotApplied() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        webhook(order.getId(), 100000, "pay_C3", "plink_OTHER");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.INVOICED);
        assertThat(alertRepository.findAll()).extracting(a -> a.getType()).containsExactly("PAYMENT_UNROUTABLE");
    }

    @Test
    void cancel_revokesLink_andLatePaymentIsFlaggedNotConfirmed() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        commercialOrderService.cancel(order.getId());
        verify(razorpayService).cancelPaymentLink("plink_COM1");

        webhook(order.getId(), 100000, "pay_LATE", "plink_COM1");
        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(alertRepository.findAll()).extracting(a -> a.getType()).containsExactly("PAYMENT_FOR_INACTIVE_ORDER");
    }

    @Test
    void manualMarkPaid_revokesTheOpenLink() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        commercialOrderService.markPaid(order.getId());

        verify(razorpayService).cancelPaymentLink("plink_COM1");
        assertThat(commercialOrderService.listCommercial().get(0).paymentLinkUrl()).isNull();
    }

    @Test
    void markPaidWithoutLink_neverCallsRazorpay() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.markPaid(order.getId());
        verify(razorpayService, never()).cancelPaymentLink(any());
    }

    @Test
    void adminPage_createsLink_andShowsCopyAndSendViaBot() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");

        mvc.perform(post("/admin/commercial/" + order.getId() + "/payment-link")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("flash"));

        mvc.perform(get("/admin/commercial").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("value=\"https://rzp.io/i/com1\"")))
                .andExpect(content().string(Matchers.containsString("Send invoice + link")))
                .andExpect(content().string(Matchers.not(Matchers.containsString("Create link only"))));
    }

    @Test
    void createLink_withoutGateway_showsErrorNotCrash() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        when(razorpayService.isConfigured()).thenReturn(false);

        mvc.perform(post("/admin/commercial/" + order.getId() + "/payment-link")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", "Razorpay is not configured on this server."));
        mvc.perform(get("/admin/commercial").with(user("admin").roles("ADMIN")))
                .andExpect(content().string(Matchers.containsString("Send invoice + payment link")))
                .andExpect(content().string(Matchers.containsString("Create link only")));
    }

    @Test
    void sendLink_inWindow_botSendsTheLink_andTurnsOnCustomerUpdates() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950", false);
        textsReturn(SendOutcome.SENT);
        when(whatsAppClient.uploadMedia(any(), any(), any())).thenReturn("MID");

        mvc.perform(post("/admin/commercial/" + order.getId() + "/send-link")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flash", Matchers.containsString("sent on WhatsApp")));

        verify(whatsAppClient).sendDocument(eq("919000000001"), eq("MID"),
                eq("Invoice-" + order.getInvoiceNumber() + ".pdf"), any());
        assertThat(sentTexts).anySatisfy(t -> assertThat(t)
                .contains("https://rzp.io/i/com1").contains(order.getInvoiceNumber()).contains("\u20b91,000"));
        assertThat(orderRepository.findById(order.getId()).orElseThrow().isNotifyCustomer()).isTrue();
        verify(whatsAppClient, never()).sendTemplate(any(), any(), any());
    }

    @Test
    void sendLink_outOfWindow_sendsTheInvoiceTemplateWithThePdf() throws Exception {
        customer.setLastInboundAt(LocalDateTime.now().minusHours(30));
        customerRepository.save(customer);
        Order order = invoice(SellerProfileType.COMPANY, "950");
        when(whatsAppClient.uploadMedia(any(), any(), any())).thenReturn("MID");
        when(whatsAppClient.sendTemplateWithDocument(any(), any(), any(), any(), any())).thenReturn(SendOutcome.SENT);

        assertThat(commercialOrderService.sendPaymentLink(order.getId())).isEqualTo(SendOutcome.SENT);

        verify(whatsAppClient).sendTemplateWithDocument(eq("919000000001"), eq("commercial_invoice"), eq("MID"),
                eq("Invoice-" + order.getInvoiceNumber() + ".pdf"),
                argThat(p -> p.size() == 5 && p.get(4).equals("https://rzp.io/i/com1")));
        verify(whatsAppClient, never()).sendTemplate(any(), any(), any());
    }

    @Test
    void companyInvoicePdf_carriesTheLinkNotAQr() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");

        String text = pdfText(commercialOrderService.invoicePdf(order.getId()));

        assertThat(text).contains("https://rzp.io/i/com1").contains("valid until").doesNotContain("Scan to pay");
        assertThat(paymentRepository.findByOrder(order).orElseThrow().getGatewayLinkExpiresAt()).isNotNull();
    }

    @Test
    void individualInvoicePdf_keepsTheUpiQr_andNeverCreatesALink() throws Exception {
        Order order = invoice(SellerProfileType.INDIVIDUAL, "950");

        String text = pdfText(commercialOrderService.invoicePdf(order.getId()));

        assertThat(text).contains("Scan to pay").doesNotContain("rzp.io");
        verify(razorpayService, never()).createPaymentLink(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void companyInvoice_defaultsToRazorpay_individualIsAlwaysUpiQr() {
        assertThat(invoice(SellerProfileType.COMPANY, "950").getPaymentMethod())
                .isEqualTo(CommercialPaymentMethod.RAZORPAY);
        assertThat(invoice(SellerProfileType.INDIVIDUAL, "950", CommercialPaymentMethod.RAZORPAY).getPaymentMethod())
                .isEqualTo(CommercialPaymentMethod.UPI_QR);
    }

    @Test
    void companyUpiQrInvoice_pdfCarriesTheCompanyQr_andNoLinkIsCreated() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950", CommercialPaymentMethod.UPI_QR);

        String text = pdfText(commercialOrderService.invoicePdf(order.getId()));

        assertThat(text).contains("Scan to pay").doesNotContain("rzp.io");
        assertThatThrownBy(() -> commercialOrderService.createPaymentLink(order.getId()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("UPI QR");
        verify(razorpayService, never()).createPaymentLink(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void switchingToUpiQr_cancelsTheOpenLink_andBackToRazorpayIssuesOne() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());

        mvc.perform(post("/admin/commercial/" + order.getId() + "/payment-method").param("method", "UPI_QR")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flash", Matchers.containsString("UPI QR")));

        verify(razorpayService).cancelPaymentLink("plink_COM1");
        assertThat(orderRepository.findById(order.getId()).orElseThrow().getPaymentMethod())
                .isEqualTo(CommercialPaymentMethod.UPI_QR);
        assertThat(commercialOrderService.listCommercial().get(0).paymentLinkUrl()).isNull();
        mvc.perform(get("/admin/commercial").with(user("admin").roles("ADMIN")))
                .andExpect(content().string(Matchers.containsString("Use Razorpay")))
                .andExpect(content().string(Matchers.not(Matchers.containsString("Create link only"))));

        commercialOrderService.changePaymentMethod(order.getId(), CommercialPaymentMethod.RAZORPAY);
        when(razorpayService.createPaymentLink(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new RazorpayService.PaymentLink("plink_COM2", "https://rzp.io/i/com2"));
        assertThat(pdfText(commercialOrderService.invoicePdf(order.getId()))).contains("https://rzp.io/i/com2");
    }

    @Test
    void individualInvoice_cannotSwitchToRazorpay() {
        Order order = invoice(SellerProfileType.INDIVIDUAL, "950");
        assertThatThrownBy(() -> commercialOrderService.changePaymentMethod(order.getId(), CommercialPaymentMethod.RAZORPAY))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("UPI QR");
    }

    @Test
    void newForm_offersBothMethods_withRazorpayDefault() throws Exception {
        mvc.perform(get("/admin/commercial/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("<option value=\"RAZORPAY\" selected>")))
                .andExpect(content().string(Matchers.containsString("<option value=\"UPI_QR\">")));
    }

    private static String pdfText(byte[] pdf) throws Exception {
        try (var reader = new com.lowagie.text.pdf.PdfReader(pdf)) {
            var extractor = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader);
            StringBuilder sb = new StringBuilder();
            for (int page = 1; page <= reader.getNumberOfPages(); page++) sb.append(extractor.getTextFromPage(page));
            return sb.toString();
        }
    }

    @Test
    void sendLink_outOfWindow_usesThePaymentLinkTemplate() throws Exception {
        customer.setLastInboundAt(LocalDateTime.now().minusHours(30));
        customerRepository.save(customer);
        Order order = invoice(SellerProfileType.COMPANY, "950");
        when(whatsAppClient.sendTemplate(any(), any(), any())).thenReturn(SendOutcome.SENT);

        assertThat(commercialOrderService.sendPaymentLink(order.getId())).isEqualTo(SendOutcome.SENT);

        verify(whatsAppClient).sendTemplate(eq("919000000001"), eq("order_payment_link"),
                argThat(p -> p.size() == 5 && p.get(0).equals("Test") && p.get(1).equals(order.getInvoiceNumber())
                        && p.get(2).equals("1,000") && p.get(4).equals("https://rzp.io/i/com1")));
    }

    @Test
    void sendLink_whatsAppRejects_showsErrorButKeepsTheLink() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        textsReturn(SendOutcome.FAILED);

        mvc.perform(post("/admin/commercial/" + order.getId() + "/send-link")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", Matchers.containsString("order_payment_link")));
        assertThat(commercialOrderService.listCommercial().get(0).paymentLinkUrl()).isEqualTo("https://rzp.io/i/com1");
    }

    @Test
    void webhookPayment_sendsConfirmationAutomatically_whenUpdatesAreOn() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        commercialOrderService.createPaymentLink(order.getId());
        sentTexts.clear();

        webhook(order.getId(), 100000, "pay_C1", "plink_COM1");
        assertThat(sentTexts).anySatisfy(t -> assertThat(t).contains("order confirmed"));

        sentTexts.clear();
        webhook(order.getId(), 100000, "pay_C1", "plink_COM1"); // retry: no second receipt
        assertThat(sentTexts).isEmpty();
    }

    @Test
    void webhookPayment_staysSilent_whenUpdatesAreOff() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950", false);
        commercialOrderService.createPaymentLink(order.getId());
        sentTexts.clear();

        webhook(order.getId(), 100000, "pay_C1", "plink_COM1");

        assertThat(orderRepository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(sentTexts).isEmpty();
        assertThat(alertRepository.findAll().get(0).getMessage()).contains("download the receipt");
    }

    @Test
    void manualMarkPaid_sendsConfirmationOnce() throws Exception {
        Order order = invoice(SellerProfileType.COMPANY, "950");
        sentTexts.clear();

        commercialOrderService.markPaid(order.getId());
        assertThat(sentTexts).anySatisfy(t -> assertThat(t).contains("order confirmed"));

        sentTexts.clear();
        commercialOrderService.markPaid(order.getId());
        assertThat(sentTexts).isEmpty();
    }

    private void textsReturn(SendOutcome outcome) {
        doAnswer(inv -> { sentTexts.add(inv.getArgument(1, String.class)); return outcome; })
                .when(whatsAppClient).sendText(any(), any());
    }

    private Order invoice(SellerProfileType seller, String unitPrice) {
        return invoice(seller, unitPrice, true);
    }

    private Order invoice(SellerProfileType seller, String unitPrice, boolean notifyCustomer) {
        return invoice(seller, unitPrice, CommercialPaymentMethod.RAZORPAY, notifyCustomer);
    }

    private Order invoice(SellerProfileType seller, String unitPrice, CommercialPaymentMethod method) {
        return invoice(seller, unitPrice, method, true);
    }

    private Order invoice(SellerProfileType seller, String unitPrice, CommercialPaymentMethod method,
                          boolean notifyCustomer) {
        MenuItem lemon = itemRepository.findFirstByNameAndActiveTrue("Lemon Tea Cake").orElseThrow();
        return commercialOrderService.createInvoice(
                "Test User", "9000000001", null, LocalDate.now().plusDays(20), "Flat 1", null,
                new BigDecimal("50"), seller, method, notifyCustomer,
                List.of(new CommercialOrderService.Line(lemon.getId(), null, new BigDecimal(unitPrice), 1, false)));
    }

    private org.springframework.http.ResponseEntity<String> webhook(Long orderId, long paise, String paymentId,
                                                                  String linkId) {
        String body = "{\"event\":\"payment_link.paid\",\"payload\":{"
                + "\"payment_link\":{\"entity\":{\"id\":\"" + linkId + "\",\"amount_paid\":" + paise
                + ",\"currency\":\"INR\",\"notes\":{\"kind\":\"COMMERCIAL\",\"orderId\":\"" + orderId + "\"}}},"
                + "\"payment\":{\"entity\":{\"id\":\"" + paymentId + "\",\"currency\":\"INR\"}}}}";
        return webhookController.handle(body, "sig");
    }
}
