package com.tranche.bakery.alert;

import java.time.LocalDateTime;
import java.util.List;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.whatsapp.WhatsAppClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class AlertService {

    private final AlertRepository alertRepository;
    private final WhatsAppClient whatsAppClient;
    private final TelegramNotifier telegramNotifier;
    private final CustomerRepository customerRepository;

    @Value("${bakery.admin.phone:}")
    private String adminPhone;

    // Approved Utility template for alerts outside the admin's 24h window; blank = free-form only.
    @Value("${bakery.admin.alert-template:}")
    private String adminTemplate;

    // Not @Transactional: the alert row must commit before the network sends, so a stalled send can't lose it.
    public void raise(String type, String message, Long orderId, String customerPhone) {
        Alert alert = new Alert();
        alert.setType(type);
        alert.setMessage(message);
        alert.setOrderId(orderId);
        alert.setCustomerPhone(customerPhone);
        alertRepository.save(alert);
        log.warn("ALERT [{}] order={} customer={} — {}", type, orderId, customerPhone, message);

        String adminText = "⚠️ *Bakery Alert* [" + type + "]\n\n" + message +
                (orderId != null ? "\nOrder ID: " + orderId : "") +
                (customerPhone != null ? "\nCustomer: " + customerPhone : "");

        // Telegram — reliable admin channel, not subject to WhatsApp's 24h window.
        telegramNotifier.send(adminText);

        // Never WhatsApp the admin about a WhatsApp delivery failure: the same channel is down,
        // so this send fails too and each failure spawns another failure alert — a loop that
        // floods the dashboard. Delivery failures are still recorded above for the dashboard.
        boolean isDeliveryFailure = "DELIVERY_FAILURE".equals(type);
        if (adminPhone != null && !adminPhone.isBlank() && !isDeliveryFailure) {
            try {
                if (adminTemplate == null || adminTemplate.isBlank() || adminInWindow()) {
                    whatsAppClient.sendText(adminPhone, adminText);
                } else {
                    String details = message + (orderId != null ? "\nOrder ID: " + orderId : "")
                            + (customerPhone != null ? "\nCustomer: " + customerPhone : "");
                    whatsAppClient.sendTemplate(adminPhone, adminTemplate, List.of(title(type), templateParam(details)));
                }
            } catch (Exception e) {
                log.error("Failed to send admin WhatsApp alert: {}", e.getMessage());
            }
        }
    }

    public void raise(String type, String message) {
        raise(type, message, null, null);
    }

    // Same 23h30m margin as CustomerNotifier: free-form only while the admin's own window is surely open.
    private boolean adminInWindow() {
        String digits = adminPhone.replaceAll("\\D", "");
        String full = digits.length() == 10 ? "91" + digits : digits;
        LocalDateTime last = customerRepository.findByPhone(full)
                .or(() -> customerRepository.findByPhone(digits))
                .map(Customer::getLastInboundAt).orElse(null);
        return last != null && last.isAfter(LocalDateTime.now().minusHours(23).minusMinutes(30));
    }

    static String title(String type) {
        String words = type == null ? "Alert" : type.replace('_', ' ').trim().toLowerCase();
        return words.isEmpty() ? "Alert" : Character.toUpperCase(words.charAt(0)) + words.substring(1);
    }

    // Meta rejects template params containing newlines, tabs or 4+ consecutive spaces (error 132018).
    static String templateParam(String text) {
        String flat = (text == null ? "" : text).strip().replaceAll("\\s*\\R+\\s*", " \u00b7 ")
                .replaceAll("[\\t ]+", " ").trim();
        if (flat.isEmpty()) return "-";
        return flat.length() <= 700 ? flat : flat.substring(0, 697) + "...";
    }

    @Transactional
    public void resolveAll() {
        alertRepository.resolveAll();
    }

    @Transactional
    public void resolve(Long id) {
        alertRepository.resolveById(id);
    }
}
