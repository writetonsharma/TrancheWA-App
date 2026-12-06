package com.tranche.bakery.marketing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.tranche.bakery.FlowScenarioBase;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderStatus;
import com.tranche.bakery.whatsapp.SendOutcome;
import com.tranche.bakery.whatsapp.SendResult;
import com.tranche.bakery.whatsapp.WhatsAppMessage;

class MarketingTest extends FlowScenarioBase {

    @Autowired
    MarketingService marketingService;
    @Autowired
    MarketingCampaignRepository campaignRepository;

    @AfterEach
    void removeTestCampaigns() {
        jdbcTemplate.update("DELETE FROM marketing_sends WHERE campaign_id IN "
                + "(SELECT id FROM marketing_campaigns WHERE template_name LIKE 'zz_%')");
        jdbcTemplate.update("DELETE FROM marketing_campaigns WHERE template_name LIKE 'zz_%'");
    }

    private void orderFor(Customer c) {
        Order o = new Order();
        o.setCustomer(c);
        o.setStatus(OrderStatus.CONFIRMED);
        orderRepository.save(o);
    }

    private MarketingCampaign millet() {
        return marketingService.campaigns().stream()
                .filter(c -> c.getTemplateName().equals("new_millet_loaf")).findFirst().orElseThrow();
    }

    private MarketingCampaign testCampaign(MarketingCampaign.ButtonLayout layout, boolean active) {
        return marketingService.saveCampaign(null, new MarketingService.CampaignForm("ZZ test", "zz_test", "en_US",
                "Hi {{1}}", layout, null, active));
    }

    @Test
    void broadcast_sendsToOptedInOnly_withFirstNameAndButtons_andRecordsSends() {
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.T1"));

        orderFor(customer); // base customer: opted in, name "Test User"

        Customer optedOut = new Customer();
        optedOut.setPhone("919000000002");
        optedOut.setName("Ravi Kumar");
        optedOut.setMarketingOptIn(false);
        optedOut = customerRepository.save(optedOut);
        orderFor(optedOut);

        assertThat(marketingService.audience()).extracting(Customer::getPhone)
                .contains("919000000001", "919000000002");

        MarketingCampaign millet = millet();
        assertThat(millet.getButtonLayout()).isEqualTo(MarketingCampaign.ButtonLayout.ORDER_NOW_REPLY);
        var result = marketingService.broadcast(millet.getId(),
                List.of(customer.getId(), customer.getId(), optedOut.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg"));

        assertThat(result.sent()).isEqualTo(1);
        assertThat(result.skipped()).isEqualTo(1);
        verify(whatsAppClient).sendMarketingTemplate("919000000001", "new_millet_loaf", "en",
                WhatsAppMessage.ImageParam.ofLink("https://img/bread.jpg"),
                List.of("Test"), List.of("order_now", "stop_promotions"));
        verify(whatsAppClient, never())
                .sendMarketingTemplate(eq("919000000002"), any(), any(), any(), anyList(), anyList());
        assertThat(marketingService.lastSent(millet.getId())).containsOnlyKeys(customer.getId());
    }

    @Test
    void websiteLinkLayout_sendsOnlyTheStopPayload_andUsesCampaignLanguage() {
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.T2"));
        MarketingCampaign campaign = testCampaign(MarketingCampaign.ButtonLayout.WEBSITE_LINK, true);
        var image = new MarketingService.HeaderImage(WhatsAppMessage.ImageParam.ofMediaId("MID"), "upload: x.jpg");

        marketingService.broadcast(campaign.getId(), List.of(customer.getId()), image);

        verify(whatsAppClient).sendMarketingTemplate(eq("919000000001"), eq("zz_test"), eq("en_US"),
                eq(WhatsAppMessage.ImageParam.ofMediaId("MID")), eq(List.of("Test")),
                eq(java.util.Arrays.asList(null, "stop_promotions")));
        assertThat(marketingService.lastSent(campaign.getId())).containsOnlyKeys(customer.getId());
        assertThat(marketingService.lastSent(millet().getId())).isEmpty();
    }

    @Test
    void failedSend_isNotRecorded_andInactiveCampaignIsRejected() {
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.of(SendOutcome.FAILED));
        MarketingCampaign millet = millet();
        var result = marketingService.broadcast(millet.getId(), List.of(customer.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg"));
        assertThat(result.failed()).isEqualTo(1);
        assertThat(marketingService.lastSent(millet.getId())).isEmpty();

        MarketingCampaign hidden = testCampaign(MarketingCampaign.ButtonLayout.WEBSITE_LINK, false);
        assertThatThrownBy(() -> marketingService.broadcast(hidden.getId(), List.of(customer.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deliveryStatuses_followTheSendByMessageId_andOnlyMoveForward() {
        MarketingCampaign campaign = testCampaign(MarketingCampaign.ButtonLayout.WEBSITE_LINK, true);
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.ZZ1"));
        marketingService.broadcast(campaign.getId(), List.of(customer.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg"));
        assertThat(marketingService.lastSent(campaign.getId()).get(customer.getId()).label()).isEqualTo("Sent");

        marketingService.recordDeliveryStatus("wamid.OTHER", "failed", "131049"); // not a promotion: ignored
        marketingService.recordDeliveryStatus("wamid.ZZ1", "sent", null);
        marketingService.recordDeliveryStatus("wamid.ZZ1", "failed", "131049");
        var last = marketingService.lastSent(campaign.getId()).get(customer.getId());
        assertThat(last.failed()).isTrue();
        assertThat(last.label()).isEqualTo("Not delivered");
        assertThat(last.failureCode()).isEqualTo("131049");
        assertThat(last.reason()).contains("day or two");

        marketingService.recordDeliveryStatus("wamid.ZZ1", "sent", null); // late, out of order: ignored
        assertThat(marketingService.lastSent(campaign.getId()).get(customer.getId()).failed()).isTrue();

        // A retry that gets through replaces the failure as the customer's latest send.
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.ZZ2"));
        marketingService.broadcast(campaign.getId(), List.of(customer.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg"));
        marketingService.recordDeliveryStatus("wamid.ZZ2", "read", null);
        marketingService.recordDeliveryStatus("wamid.ZZ2", "delivered", null); // read already: stays read
        last = marketingService.lastSent(campaign.getId()).get(customer.getId());
        assertThat(last.label()).isEqualTo("Read");
        assertThat(last.failureCode()).isNull();
    }

    @Test
    void websiteSignInWithoutOrder_isInAudience_andUnknownNameGreetsThere() {
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.U1"));
        Customer signedIn = new Customer();
        signedIn.setPhone("919000000003");
        signedIn.setName("unKnown");
        signedIn.setLastWebActivityAt(java.time.LocalDateTime.now());
        signedIn = customerRepository.save(signedIn);
        Customer neverSeen = new Customer();
        neverSeen.setPhone("919000000004");
        customerRepository.save(neverSeen);

        assertThat(marketingService.audience()).extracting(Customer::getPhone)
                .contains("919000000003").doesNotContain("919000000004");

        MarketingCampaign campaign = testCampaign(MarketingCampaign.ButtonLayout.WEBSITE_LINK, true);
        marketingService.broadcast(campaign.getId(), List.of(signedIn.getId()),
                MarketingService.HeaderImage.link("https://img/bread.jpg"));
        verify(whatsAppClient).sendMarketingTemplate(eq("919000000003"), eq("zz_test"), eq("en_US"),
                any(), eq(List.of("there")), anyList());
    }

    @Test
    void saveCampaign_validatesMetaNamesAndLinks() {
        var layout = MarketingCampaign.ButtonLayout.WEBSITE_LINK;
        for (var bad : List.of(
                new MarketingService.CampaignForm("", "zz_ok", "en", null, layout, null, true),
                new MarketingService.CampaignForm("ZZ", "ZZ-Bad", "en", null, layout, null, true),
                new MarketingService.CampaignForm("ZZ", "zz_ok", "english", null, layout, null, true),
                new MarketingService.CampaignForm("ZZ", "zz_ok", "en", null, null, null, true),
                new MarketingService.CampaignForm("ZZ", "zz_ok", "en", null, layout, "http://x.in/a.jpg", true),
                new MarketingService.CampaignForm("ZZ", "zz_ok", "en", "x".repeat(1025), layout, null, true))) {
            assertThatThrownBy(() -> marketingService.saveCampaign(null, bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(campaignRepository.findAll()).noneMatch(c -> c.getTemplateName().equals("zz_ok"));
    }

    @Test
    void templateJson_skipsStaticUrlButton_keepsButtonIndex_andCarriesMediaId() throws Exception {
        var message = WhatsAppMessage.templateMessage("919000000001", "zz_test", "en",
                WhatsAppMessage.ImageParam.ofMediaId("MID"), List.of("Asha"), java.util.Arrays.asList(null, "stop_promotions"));
        var json = new ObjectMapper().valueToTree(message).get("template").get("components");
        assertThat(json).hasSize(3);
        assertThat(json.get(0).get("parameters").get(0).get("image").toString()).isEqualTo("{\"id\":\"MID\"}");
        assertThat(json.get(2).get("type").asText()).isEqualTo("button");
        assertThat(json.get(2).get("index").asText()).isEqualTo("1");
        assertThat(json.get(2).get("parameters").get(0).get("payload").asText()).isEqualTo("stop_promotions");
    }

    @Test
    void stopPromotions_button_optsOut() {
        assertThat(customer.isMarketingOptIn()).isTrue();
        flowEngine.handle(customer, conversation, "button", "stop_promotions", NullNode.getInstance());
        assertThat(customerRepository.findById(customer.getId()).orElseThrow().isMarketingOptIn()).isFalse();
    }

    @Test
    void typedStop_optsOut() {
        send("stop");
        assertThat(customerRepository.findById(customer.getId()).orElseThrow().isMarketingOptIn()).isFalse();
    }

    @Test
    void orderNow_button_startsOrderFlow() {
        flowEngine.handle(customer, conversation, "button", "order_now", NullNode.getInstance());
        reloadConversation();
        assertState("ORDER_SELECT_CATEGORY");
    }
}
