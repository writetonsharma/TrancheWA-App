package com.tranche.bakery.marketing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.FlowScenarioBase;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderStatus;
import com.tranche.bakery.whatsapp.SendResult;
import com.tranche.bakery.whatsapp.WhatsAppMessage;

@AutoConfigureMockMvc
class AdminMarketingControllerTest extends FlowScenarioBase {

    private static final String GALLERY_PHOTO = "https://www.tranchebakery.in/Images/Products/Millet/MilletWheat2.jpg";

    @Autowired MockMvc mvc;
    @Autowired MarketingService marketingService;
    @Autowired MarketingCampaignRepository campaignRepository;

    private Long milletId;

    @BeforeEach
    void setUp() {
        Order o = new Order();
        o.setCustomer(customer);
        o.setStatus(OrderStatus.CONFIRMED);
        orderRepository.save(o);
        milletId = marketingService.campaigns().stream()
                .filter(c -> c.getTemplateName().equals("new_millet_loaf")).findFirst().orElseThrow().getId();
        when(whatsAppClient.sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList()))
                .thenReturn(SendResult.sent("wamid.A1"));
    }

    @AfterEach
    void removeTestCampaigns() {
        jdbcTemplate.update("DELETE FROM marketing_sends WHERE campaign_id IN "
                + "(SELECT id FROM marketing_campaigns WHERE template_name LIKE 'zz_%')");
        jdbcTemplate.update("DELETE FROM marketing_campaigns WHERE template_name LIKE 'zz_%'");
    }

    @Test
    void pageShowsMessageGalleryAndCustomers_andMarksWhoAlreadyGotIt() throws Exception {
        mvc.perform(get("/admin/marketing").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("New Millet &amp; Whole Wheat Loaf")))
                .andExpect(content().string(Matchers.containsString("MilletWheat1-thumb.jpg")))
                .andExpect(content().string(Matchers.containsString("Test User")))
                .andExpect(content().string(Matchers.containsString("Not yet")));

        marketingService.broadcast(milletId, List.of(customer.getId()), MarketingService.HeaderImage.link(GALLERY_PHOTO));

        mvc.perform(get("/admin/marketing").param("campaign", milletId.toString()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("badge bg-warning text-dark\">Sent ")))
                .andExpect(content().string(Matchers.containsString("data-sent=\"true\"")))
                .andExpect(content().string(Matchers.not(Matchers.containsString("checked=\"checked\" data-sent=\"true\""))));

        marketingService.recordDeliveryStatus("wamid.A1", "failed", "131049");

        mvc.perform(get("/admin/marketing").param("campaign", milletId.toString()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("badge bg-danger\">Not delivered ")))
                .andExpect(content().string(Matchers.containsString("Try again in a day or two.")))
                .andExpect(content().string(Matchers.containsString("data-failed=\"true\"")));
    }

    @Test
    void optedOutCustomer_canBeOptedBackIn() throws Exception {
        customer.setMarketingOptIn(false);
        customerRepository.save(customer);

        mvc.perform(get("/admin/marketing").param("campaign", milletId.toString()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("/admin/marketing/customers/" + customer.getId()
                        + "/opt-in?campaign=" + milletId)))
                .andExpect(content().string(Matchers.containsString("id=\"optInForm\"")));

        mvc.perform(post("/admin/marketing/customers/" + customer.getId() + "/opt-in")
                        .param("campaign", milletId.toString()).with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/admin/marketing?campaign=" + milletId))
                .andExpect(flash().attribute("flash", "Test User will get promotions again."));
        assertThat(customerRepository.findById(customer.getId()).orElseThrow().isMarketingOptIn()).isTrue();

        mvc.perform(post("/admin/marketing/customers/999999/opt-in").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(redirectedUrl("/admin/marketing"))
                .andExpect(flash().attribute("error", "Customer not found."));
    }

    @Test
    void sendWithGalleryPhoto() throws Exception {
        mvc.perform(multipart("/admin/marketing/send").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("customerIds", customer.getId().toString())
                        .param("photoSource", "gallery").param("galleryUrl", GALLERY_PHOTO))
                .andExpect(redirectedUrl("/admin/marketing?campaign=" + milletId))
                .andExpect(flash().attribute("flash", "Broadcast complete: 1 sent, 0 skipped (opted out), 0 failed."));
        verify(whatsAppClient).sendMarketingTemplate(eq("919000000001"), eq("new_millet_loaf"), eq("en"),
                eq(WhatsAppMessage.ImageParam.ofLink(GALLERY_PHOTO)), eq(List.of("Test")), anyList());
    }

    @Test
    void sendWithUploadedPhoto_usesOneMediaIdForEveryone() throws Exception {
        when(whatsAppClient.uploadMedia(any(), anyString(), anyString())).thenReturn("MID");
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
        mvc.perform(multipart("/admin/marketing/send")
                        .file(new MockMultipartFile("imageFile", "xmas.jpg", "image/jpeg", jpeg))
                        .with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("customerIds", customer.getId().toString())
                        .param("photoSource", "upload"))
                .andExpect(flash().attributeExists("flash"));
        verify(whatsAppClient).uploadMedia(jpeg, "xmas.jpg", "image/jpeg");
        verify(whatsAppClient).sendMarketingTemplate(eq("919000000001"), eq("new_millet_loaf"), eq("en"),
                eq(WhatsAppMessage.ImageParam.ofMediaId("MID")), anyList(), anyList());
    }

    @Test
    void rejectsPhotosOutsideTheGallery_nonImages_plainHttp_andNoCustomers() throws Exception {
        mvc.perform(multipart("/admin/marketing/send").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("customerIds", customer.getId().toString())
                        .param("photoSource", "gallery").param("galleryUrl", "https://evil.example/x.jpg"))
                .andExpect(flash().attribute("error", "Pick a photo from the website gallery."));
        mvc.perform(multipart("/admin/marketing/send")
                        .file(new MockMultipartFile("imageFile", "x.jpg", "image/jpeg", "<svg/>".getBytes()))
                        .with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("customerIds", customer.getId().toString())
                        .param("photoSource", "upload"))
                .andExpect(flash().attribute("error", "Upload a JPEG or PNG photo."));
        mvc.perform(multipart("/admin/marketing/send").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("customerIds", customer.getId().toString())
                        .param("photoSource", "url").param("imageUrl", "http://www.tranchebakery.in/a.jpg"))
                .andExpect(flash().attribute("error", "Enter a public https:// image link."));
        mvc.perform(multipart("/admin/marketing/send").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("campaignId", milletId.toString()).param("photoSource", "gallery")
                        .param("galleryUrl", GALLERY_PHOTO))
                .andExpect(flash().attribute("error", "Select at least one customer to message."));
        verify(whatsAppClient, never()).uploadMedia(any(), anyString(), anyString());
        verify(whatsAppClient, never()).sendMarketingTemplate(anyString(), anyString(), anyString(), any(), anyList(), anyList());
    }

    @Test
    void createAndUpdateMessageType() throws Exception {
        mvc.perform(post("/admin/marketing/campaigns").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("title", "ZZ Christmas").param("templateName", "zz_christmas").param("languageCode", "en")
                        .param("buttonLayout", "WEBSITE_LINK").param("bodyPreview", "Hi {{1}}")
                        .param("defaultImageUrl", "").param("active", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flash", "Saved message type 'ZZ Christmas'."));
        MarketingCampaign saved = campaignRepository.findAll().stream()
                .filter(c -> c.getTemplateName().equals("zz_christmas")).findFirst().orElseThrow();
        assertThat(saved.isActive()).isTrue();
        assertThat(saved.getButtonLayout()).isEqualTo(MarketingCampaign.ButtonLayout.WEBSITE_LINK);
        assertThat(saved.getDefaultImageUrl()).isNull();

        // Unticked "Show for sending" sends no field at all.
        mvc.perform(post("/admin/marketing/campaigns/" + saved.getId()).with(user("admin").roles("ADMIN")).with(csrf())
                        .param("title", "ZZ Christmas").param("templateName", "zz_christmas").param("languageCode", "en")
                        .param("buttonLayout", "WEBSITE_LINK").param("defaultImageUrl", GALLERY_PHOTO))
                .andExpect(redirectedUrl("/admin/marketing?campaign=" + saved.getId()));
        saved = campaignRepository.findById(saved.getId()).orElseThrow();
        assertThat(saved.isActive()).isFalse();
        assertThat(saved.getDefaultImageUrl()).isEqualTo(GALLERY_PHOTO);

        mvc.perform(post("/admin/marketing/campaigns").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("title", "ZZ Bad").param("templateName", "ZZ Bad").param("buttonLayout", "WEBSITE_LINK"))
                .andExpect(flash().attributeExists("error"));
    }
}
