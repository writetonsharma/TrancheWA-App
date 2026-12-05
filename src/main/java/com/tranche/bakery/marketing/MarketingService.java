package com.tranche.bakery.marketing;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tranche.bakery.admin.AdminMessage;
import com.tranche.bakery.admin.AdminMessageRepository;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.whatsapp.SendOutcome;
import com.tranche.bakery.whatsapp.WhatsAppClient;
import com.tranche.bakery.whatsapp.WhatsAppMessage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Promotional WhatsApp broadcasts. Each message type (campaign) is one approved MARKETING template
 * (image header + first-name body + buttons); the admin picks the type, the photo and the customers.
 * Opting out (STOP / the button) is handled in FlowEngine.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MarketingService {

    private final CustomerRepository customerRepository;
    private final WhatsAppClient whatsAppClient;
    private final AdminMessageRepository adminMessageRepository;
    private final MarketingCampaignRepository campaignRepository;
    private final MarketingSendRepository sendRepository;

    /** The photo for one broadcast and how it is recorded in the send log. */
    public record HeaderImage(WhatsAppMessage.ImageParam param, String ref) {
        public static HeaderImage link(String url) { return new HeaderImage(WhatsAppMessage.ImageParam.ofLink(url), url); }
    }

    public record CampaignForm(String title, String templateName, String languageCode, String bodyPreview,
                               MarketingCampaign.ButtonLayout buttonLayout, String defaultImageUrl, boolean active) { }

    public List<Customer> audience() {
        return customerRepository.findMarketingAudience();
    }

    public List<MarketingCampaign> campaigns() {
        return campaignRepository.findAllByOrderByIdAsc();
    }

    /** When each customer last received this message type (customer id -> time). */
    public Map<Long, LocalDateTime> lastSent(Long campaignId) {
        Map<Long, LocalDateTime> result = new HashMap<>();
        if (campaignId == null) return result;
        for (var row : sendRepository.lastSends(campaignId)) result.put(row.getCustomerId(), row.getLastSentAt());
        return result;
    }

    /** Upload a one-off photo to WhatsApp; the media id is reused for every recipient of this broadcast. */
    public HeaderImage uploadImage(byte[] bytes, String filename, String mimeType) {
        String mediaId = whatsAppClient.uploadMedia(bytes, filename, mimeType);
        String ref = "upload: " + filename;
        return new HeaderImage(WhatsAppMessage.ImageParam.ofMediaId(mediaId), ref.length() > 500 ? ref.substring(0, 500) : ref);
    }

    /** Send one message type to the chosen customers; opted-out ones are skipped. */
    @Transactional
    public BroadcastResult broadcast(Long campaignId, List<Long> customerIds, HeaderImage image) {
        MarketingCampaign campaign = campaignRepository.findById(campaignId).filter(MarketingCampaign::isActive)
                .orElseThrow(() -> new IllegalArgumentException("Choose an active message type."));
        int sent = 0, skipped = 0, failed = 0;
        for (Long id : new LinkedHashSet<>(customerIds)) {
            Customer c = customerRepository.findById(id).orElse(null);
            if (c == null || !c.isMarketingOptIn()) { skipped++; continue; }
            SendOutcome outcome = whatsAppClient.sendMarketingTemplate(c.getPhone(), campaign.getTemplateName(),
                    campaign.getLanguageCode(), image.param(), List.of(firstName(c)), campaign.getButtonLayout().payloads());
            if (outcome == SendOutcome.SENT) {
                sent++;
                MarketingSend send = new MarketingSend();
                send.setCampaign(campaign);
                send.setCustomer(c);
                send.setImageRef(image.ref());
                sendRepository.save(send);
                logOutbound(c, "[promotion] " + campaign.getTemplateName());
            } else {
                failed++;
                log.warn("Marketing send to {} outcome={}", c.getPhone(), outcome);
            }
        }
        log.info("Marketing broadcast '{}' -> sent={} skipped={} failed={}", campaign.getTemplateName(), sent, skipped, failed);
        return new BroadcastResult(sent, skipped, failed);
    }

    /** Create (id null) or update a message type. Throws IllegalArgumentException with a user-facing reason. */
    @Transactional
    public MarketingCampaign saveCampaign(Long id, CampaignForm form) {
        MarketingCampaign campaign = id == null ? new MarketingCampaign()
                : campaignRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("Message type not found."));
        String title = trim(form.title());
        if (title == null || title.length() > 100) throw new IllegalArgumentException("Give the message type a name (up to 100 characters).");
        String template = trim(form.templateName());
        if (template == null || !template.matches("[a-z0-9_]{1,100}"))
            throw new IllegalArgumentException("Template name must match Meta exactly: lowercase letters, digits and underscores.");
        String language = trim(form.languageCode());
        if (language == null) language = "en";
        if (!language.matches("[a-z]{2,3}(_[A-Z]{2})?")) throw new IllegalArgumentException("Language code looks wrong (e.g. en or en_US).");
        String body = trim(form.bodyPreview());
        if (body != null && body.length() > 1024) throw new IllegalArgumentException("Message text is longer than WhatsApp allows (1024).");
        if (form.buttonLayout() == null) throw new IllegalArgumentException("Choose the button layout.");
        String image = trim(form.defaultImageUrl());
        campaign.setTitle(title);
        campaign.setTemplateName(template);
        campaign.setLanguageCode(language);
        campaign.setBodyPreview(body);
        campaign.setButtonLayout(form.buttonLayout());
        campaign.setDefaultImageUrl(image == null ? null : httpsUrl(image));
        campaign.setActive(form.active());
        return campaignRepository.save(campaign);
    }

    /** A public https image link WhatsApp can fetch. Throws IllegalArgumentException otherwise. */
    public static String httpsUrl(String raw) {
        String value = trim(raw);
        if (value == null || value.length() > 500) throw new IllegalArgumentException("Enter a public https:// image link.");
        try {
            URI uri = new URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null)
                throw new IllegalArgumentException("Enter a public https:// image link.");
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Enter a public https:// image link.");
        }
        return value;
    }

    private static String trim(String value) {
        if (value == null) return null;
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }

    /** Flip a customer out of promotional messages (STOP reply or the "Stop promotions" button). */
    @Transactional
    public void optOut(Customer customer) {
        if (customer.isMarketingOptIn()) {
            customer.setMarketingOptIn(false);
            customerRepository.save(customer);
        }
    }

    private void logOutbound(Customer c, String text) {
        AdminMessage m = new AdminMessage();
        m.setCustomer(c);
        m.setDirection(AdminMessage.Direction.OUTBOUND);
        m.setMessage(text);
        adminMessageRepository.save(m);
    }

    private String firstName(Customer c) {
        if (c.getName() == null || c.getName().isBlank()) return "there";
        String first = c.getName().trim().split("\\s+")[0];
        return first.isBlank() ? "there" : first;
    }

    public record BroadcastResult(int sent, int skipped, int failed) {}
}
