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
import com.tranche.bakery.whatsapp.SendResult;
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

    /** When each customer last received this message type, and what WhatsApp reported back for it. */
    public record LastSend(LocalDateTime sentAt, String status, String failureCode) {
        public boolean failed() { return STATUS_FAILED.equals(status); }

        /** Admin badge word: Sent (no delivery report yet / older sends), Delivered, Read or Not delivered. */
        public String label() {
            if (status == null) return "Sent";
            return switch (status) {
                case "DELIVERED" -> "Delivered";
                case "READ" -> "Read";
                case STATUS_FAILED -> "Not delivered";
                default -> "Sent";
            };
        }

        /** Why a failed send did not arrive, in words the owner can act on. */
        public String reason() {
            if (!failed()) return null;
            if (failureCode == null) return "WhatsApp did not deliver it.";
            return switch (failureCode) {
                case "131049" -> "Meta's limit on promotions to this person. Try again in a day or two.";
                case "131050" -> "The customer turned off marketing messages from us in WhatsApp.";
                case "131026" -> "The phone could not receive it (not on WhatsApp or an old app).";
                default -> "WhatsApp error " + failureCode + ".";
            };
        }
    }

    static final String STATUS_ACCEPTED = "ACCEPTED";
    static final String STATUS_FAILED = "FAILED";

    /** The latest send of this message type per customer (customer id -> send). */
    public Map<Long, LastSend> lastSent(Long campaignId) {
        Map<Long, LastSend> result = new HashMap<>();
        if (campaignId == null) return result;
        for (var row : sendRepository.sendsOldestFirst(campaignId))
            result.put(row.getCustomerId(), new LastSend(row.getSentAt(), row.getDeliveryStatus(), row.getFailureCode()));
        return result;
    }

    /**
     * Apply a webhook delivery status to the promotional send with this message id (no-op for other messages).
     * Statuses can arrive out of order, so a status only moves forward: sent &lt; failed &lt; delivered &lt; read.
     */
    @Transactional
    public void recordDeliveryStatus(String messageId, String status, String errorCode) {
        if (messageId == null || messageId.isBlank() || status == null) return;
        String next = status.trim().toUpperCase(java.util.Locale.ROOT);
        if (statusRank(next) < 0) return;
        sendRepository.findFirstByWaMessageIdOrderByIdDesc(messageId).ifPresent(send -> {
            if (statusRank(next) <= statusRank(send.getDeliveryStatus())) return;
            send.setDeliveryStatus(next);
            send.setFailureCode(STATUS_FAILED.equals(next) && errorCode != null && !errorCode.isBlank()
                    ? (errorCode.length() > 20 ? errorCode.substring(0, 20) : errorCode) : null);
            send.setStatusUpdatedAt(LocalDateTime.now());
            sendRepository.save(send);
        });
    }

    private static int statusRank(String status) {
        if (status == null) return 0;
        return switch (status) {
            case STATUS_ACCEPTED -> 0;
            case "SENT" -> 1;
            case STATUS_FAILED -> 2;
            case "DELIVERED" -> 3;
            case "READ" -> 4;
            default -> -1;
        };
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
            SendResult result = whatsAppClient.sendMarketingTemplate(c.getPhone(), campaign.getTemplateName(),
                    campaign.getLanguageCode(), image.param(), List.of(firstName(c)), campaign.getButtonLayout().payloads());
            if (result.outcome() == SendOutcome.SENT) {
                sent++;
                MarketingSend send = new MarketingSend();
                send.setCampaign(campaign);
                send.setCustomer(c);
                send.setImageRef(image.ref());
                send.setWaMessageId(result.messageId());
                send.setDeliveryStatus(STATUS_ACCEPTED);
                sendRepository.save(send);
                logOutbound(c, "[promotion] " + campaign.getTemplateName());
            } else {
                failed++;
                log.warn("Marketing send to {} outcome={}", c.getPhone(), result.outcome());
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

    /** Admin switch: put an opted-out customer back on promotions (only when they asked for it). */
    @Transactional
    public Customer optIn(Long customerId) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new IllegalArgumentException("Customer not found."));
        if (!customer.isMarketingOptIn()) {
            customer.setMarketingOptIn(true);
            customerRepository.save(customer);
            log.info("Admin opted customer {} back in to promotions", customer.getId());
        }
        return customer;
    }

    private void logOutbound(Customer c, String text) {
        AdminMessage m = new AdminMessage();
        m.setCustomer(c);
        m.setDirection(AdminMessage.Direction.OUTBOUND);
        m.setMessage(text);
        adminMessageRepository.save(m);
    }

    private String firstName(Customer c) {
        // "Unknown" is the admin's placeholder for people who never gave a name.
        if (c.getName() == null || c.getName().isBlank() || c.getName().trim().equalsIgnoreCase("unknown")) return "there";
        String first = c.getName().trim().split("\\s+")[0];
        return first.isBlank() ? "there" : first;
    }

    public record BroadcastResult(int sent, int skipped, int failed) {}
}
