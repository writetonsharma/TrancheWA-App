package com.tranche.bakery.whatsapp;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.receipt.ReceiptService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Central customer-notification helper for admin/job-triggered messages that may land outside
 * WhatsApp's 24h customer-service window. WhatsApp ACCEPTS out-of-window free-form sends (HTTP 200)
 * and only reports the 131047 failure later via the status webhook, so we can't rely on the send
 * response. Instead we decide up front from the customer's last inbound time: inside the window we
 * send the warm free-form text; outside it we send the matching approved Utility template.
 * In-session flow replies never come through here — they are always in-window.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CustomerNotifier {

    private final WhatsAppClient whatsAppClient;
    private final ReceiptService receiptService;

    // The bot cannot hold a conversation, so questions go to the bakery's own WhatsApp.
    @Value("${bakery.support.whatsapp}")
    private String supportPhone;

    static final String T_CONFIRMED = "order_confirmation";
    static final String T_IN_BAKING = "order_in_baking";
    static final String T_OUT_FOR_DELIVERY = "order_out_for_delivery";
    static final String T_DELIVERED = "order_delivered";
    static final String T_DELIVERED_PLAIN = "order_delivered_plain";
    static final String T_CANCELLED = "order_cancelled";
    static final String T_DATE_CHANGED = "order_date_change";
    static final String T_UPDATE = "order_update";
    static final String T_PAYMENT_REMINDER = "payment_reminder";
    static final String T_SUB_CONFIRMED = "subscription_confirmed";
    static final String T_SUB_RENEWAL = "subscription_renewal";
    static final String T_PAYMENT_LINK = "order_payment_link";
    static final String T_INVOICE = "commercial_invoice";
    static final String T_CREDIT_ADDED = "account_credit_added";
    static final String T_PIN_REQUEST = "delivery_pin_request";

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEEE, d MMMM");

    // WhatsApp's window is 24h from the customer's last message; use a 30-min safety margin so a
    // near-boundary free-form send can't silently fail. When unsure, prefer the (always-deliverable) template.
    private static final Duration SESSION_WINDOW = Duration.ofHours(23).plusMinutes(30);

    /**
     * Payment verified: inside the window, sends the receipt PDF + a warm confirmation; outside it,
     * sends the order_confirmation template whose header carries the same receipt PDF (one message).
     */
    public void orderConfirmed(Order order) {
        orderConfirmed(order, null);
    }

    /** sellerLine is the commercial "Seller / Billed by" receipt line; null for the company identity. */
    public void orderConfirmed(Order order, String sellerLine) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        String date = deliveryDate(order);
        ReceiptService.ReceiptMedia media = receiptService.prepare(order, sellerLine);

        if (withinWindow(order)) {
            if (media != null) {
                whatsAppClient.sendDocument(phone, media.mediaId(), media.filename(),
                        "Here is your receipt. Thank you for ordering from Tranché Bakery.");
            }
            String confirmText = "✅ *Payment verified — order confirmed!*\n\n" +
                    "Order *" + ref + "* is confirmed." +
                    (order.getDeliveryDate() != null
                            ? " We'll deliver on *" + date + "* in the morning."
                            : " We'll confirm the delivery morning with you shortly.") +
                    "\n\nThank you for ordering from Tranché Bakery. 🥖";
            whatsAppClient.sendText(phone, confirmText);
        } else if (media != null) {
            whatsAppClient.sendTemplateWithDocument(phone, T_CONFIRMED, media.mediaId(), media.filename(),
                    List.of(firstName(order), ref, date));
        } else {
            log.warn("Order {} confirmation not delivered: outside 24h window and no receipt available to carry the template.", ref);
        }
    }

    public void orderInBaking(Order order) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        String date = deliveryDate(order);
        if (withinWindow(order)) {
            String text = "🔥 *Great news — your order is being baked right now!*\n\n" +
                    "Order *" + ref + "* is in the oven. " +
                    (order.getDeliveryDate() != null
                            ? "We'll deliver on *" + date + "* in the morning."
                            : "We'll deliver tomorrow morning.") +
                    " 🥖";
            whatsAppClient.sendText(phone, text);
        } else {
            whatsAppClient.sendTemplate(phone, T_IN_BAKING, List.of(firstName(order), ref, date));
        }
    }

    public void orderOutForDelivery(Order order) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        if (withinWindow(order)) {
            whatsAppClient.sendText(phone, "🚚 *Out for delivery!*\n\n" +
                    "Your order *" + ref + "* is on its way and will reach you this morning. 🥖");
        } else {
            whatsAppClient.sendTemplate(phone, T_OUT_FOR_DELIVERY, List.of(firstName(order), ref));
        }
    }

    public void orderDelivered(Order order) {
        orderDelivered(order, true);
    }

    /** askFeedback=false for customers who already answered the feedback question once. */
    public void orderDelivered(Order order, boolean askFeedback) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        if (!askFeedback) {
            if (withinWindow(order)) {
                whatsAppClient.sendText(phone, "\u2705 Your order *" + ref + "* has been delivered! We hope you love it. \uD83E\uDD56");
            } else {
                // Button-free template; until it is approved, fall back to the buttoned one so the customer is still told.
                List<String> params = List.of(firstName(order), ref);
                if (whatsAppClient.sendTemplate(phone, T_DELIVERED_PLAIN, params) != SendOutcome.SENT) {
                    whatsAppClient.sendTemplate(phone, T_DELIVERED, params);
                }
            }
            return;
        }
        if (withinWindow(order)) {
            // One message: delivered + the feedback question with two quick-reply buttons.
            whatsAppClient.sendButtons(phone,
                    "✅ Your order *" + ref + "* has been delivered! We hope you love it. 🥖\n\nHow was everything?",
                    List.of(new WhatsAppMessage.Button("fbgood", "Loved it 😍"),
                            new WhatsAppMessage.Button("fbbad", "Could be better 🙏")));
        } else {
            // order_delivered template must carry two quick-reply buttons (payloads fbgood / fbbad).
            // If the template doesn't have them yet (rollout gap), still deliver the plain notification.
            SendOutcome outcome = whatsAppClient.sendTemplateWithButtons(phone, T_DELIVERED,
                    List.of(firstName(order), ref), List.of("fbgood", "fbbad"));
            if (outcome != SendOutcome.SENT) {
                whatsAppClient.sendTemplate(phone, T_DELIVERED, List.of(firstName(order), ref));
            }
        }
    }

    /** reason may be null for a discretionary admin cancel. */
    public void orderCancelled(Order order, String reason) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        if (withinWindow(order)) {
            String text = "Your order *" + ref + "* has been cancelled." +
                    (reason != null && !reason.isBlank() ? " " + reason : "") +
                    "\n\nQuestions? Message the bakery at " + supportLink() + " and we'll be happy to help. " +
                    "Send *hi* to place a new order. 🥖";
            whatsAppClient.sendText(phone, text);
        } else {
            String templateReason = (reason != null && !reason.isBlank()) ? reason : "Cancelled by the bakery.";
            whatsAppClient.sendTemplate(phone, T_CANCELLED, List.of(firstName(order), ref, clean(templateReason)));
        }
    }

    /** Manual admin message. customer may be null (unknown phone); orderRef null means no template fallback. */
    public void customerUpdate(Customer customer, String phone, String message, String orderRef) {
        if (phone == null || phone.isBlank()) return;
        if (customer != null && withinWindow(customer)) {
            whatsAppClient.sendText(phone, message);
        } else if (orderRef != null) {
            String name = customer != null ? customer.getName() : null;
            whatsAppClient.sendTemplate(phone, T_UPDATE, List.of(firstName(name), orderRef, clean(message)));
        } else {
            whatsAppClient.sendText(phone, message);
            log.warn("Manual message to {} may not deliver: outside 24h window and no recent order to reference for a template.", phone);
        }
    }

    /** Delivery date moved by the admin. Free-form in-window, else the order_date_changed template. */
    public void orderDeliveryDateChanged(Order order) {
        String phone = phone(order);
        if (phone == null) return;
        String ref = ref(order);
        String date = deliveryDate(order);
        if (withinWindow(order)) {
            whatsAppClient.sendText(phone, "📅 *Delivery date updated*\n\n" +
                    "Your order *" + ref + "* will now be delivered on *" + date + "* in the morning.\n\n" +
                    "If this doesn't work for you, message the bakery at " + supportLink() + ". 🥖");
        } else {
            whatsAppClient.sendTemplate(phone, T_DATE_CHANGED, List.of(firstName(order), ref, date));
        }
    }

    /** Payment-screenshot reminder (job). Free-form for recent orders; template for advance ones. */
    public void paymentReminder(Order order, String freeFormText) {
        String phone = phone(order);
        if (phone == null) return;
        if (withinWindow(order)) {
            whatsAppClient.sendText(phone, freeFormText);
        } else {
            whatsAppClient.sendTemplate(phone, T_PAYMENT_REMINDER,
                    List.of(firstName(order), ref(order), deliveryDate(order)));
        }
    }

    /**
     * Commercial invoice PDF + its Razorpay link. Out of window the commercial_invoice template carries the PDF
     * in its header; if that template is unavailable, the text-only order_payment_link template still lets them pay.
     */
    public SendOutcome invoiceWithPaymentLink(Order order, String reference, String amount, String url,
                                              byte[] pdf, String filename) {
        String phone = phone(order);
        if (phone == null) return SendOutcome.FAILED;
        String date = deliveryDate(order);
        String mediaId = null;
        try {
            mediaId = pdf != null ? whatsAppClient.uploadMedia(pdf, filename, "application/pdf") : null;
        } catch (Exception e) {
            log.warn("Invoice {} PDF upload failed: {}", reference, e.getMessage());
        }
        if (withinWindow(order)) {
            if (mediaId != null) {
                whatsAppClient.sendDocument(phone, mediaId, filename, "Invoice " + reference + " from Tranch\u00e9 Bakery.");
            }
            SendOutcome outcome = whatsAppClient.sendText(phone, "Hi " + firstName(order)
                    + ", thank you for your order with Tranch\u00e9 Bakery."
                    + (mediaId != null ? " Your invoice is attached above." : "") + "\n\n"
                    + "Invoice: *" + reference + "*\nAmount: *\u20b9" + amount + "*\nDelivery: *" + date + "*\n\n"
                    + "Pay securely via Razorpay: " + url + "\n\n"
                    + "The link is valid for 24 hours. Your order is confirmed as soon as payment goes through, "
                    + "and your receipt will be sent here.");
            if (outcome != SendOutcome.WINDOW_CLOSED) return outcome;
        }
        List<String> params = List.of(firstName(order), clean(reference), clean(amount), clean(date), url);
        if (mediaId != null) {
            SendOutcome outcome = whatsAppClient.sendTemplateWithDocument(phone, T_INVOICE, mediaId, filename, params);
            if (outcome == SendOutcome.SENT) return outcome;
            log.warn("Invoice {}: {} template not accepted ({}); sending the link without the PDF",
                    reference, T_INVOICE, outcome);
        }
        return whatsAppClient.sendTemplate(phone, T_PAYMENT_LINK, params);
    }

    // --- helpers ---
    private String supportLink() {
        return "https://wa.me/" + supportPhone.replaceAll("\\D", "");
    }

    private boolean withinWindow(Order order) {
        return order.getCustomer() != null && withinWindow(order.getCustomer());
    }

    private boolean withinWindow(Customer customer) {
        LocalDateTime last = customer.getLastInboundAt();
        return last != null && last.isAfter(LocalDateTime.now().minus(SESSION_WINDOW));
    }

    /** Subscription activated (may be out of window when the admin verifies payment later). */
    public void subscriptionConfirmed(com.tranche.bakery.subscription.Subscription sub, java.time.LocalDate firstDelivery) {
        if (sub == null || sub.getCustomer() == null || sub.getCustomer().getPhone() == null) return;
        Customer customer = sub.getCustomer();
        String phone = customer.getPhone();
        String planName = sub.getPlanName();
        String day = firstDelivery != null ? firstDelivery.format(DATE_FMT) : "soon";
        if (withinWindow(customer)) {
            ReceiptService.ReceiptMedia media = receiptService.prepareSubscription(sub);
            if (media != null) {
                whatsAppClient.sendDocument(phone, media.mediaId(), media.filename(),
                        "Here is your subscription receipt. Thank you for subscribing to Tranché Bakery.");
            }
            whatsAppClient.sendText(phone, "🎉 *Your " + clean(planName) + " subscription is active!*\n\n" +
                    "Your first weekly delivery is on *" + day + "*, and we'll bring fresh bakes every week. " +
                    "Thank you for subscribing to Tranché Bakery. 🥖");
        } else {
            whatsAppClient.sendTemplate(phone, T_SUB_CONFIRMED,
                    List.of(firstName(customer.getName()), clean(planName), day));
        }
    }

    /** Subscription has ended — offer a one-tap renewal (usually out of window). */
    public void subscriptionRenewal(Customer customer, java.time.LocalDate lastDelivery) {
        if (customer == null || customer.getPhone() == null) return;
        String phone = customer.getPhone();
        String day = lastDelivery != null ? lastDelivery.format(DATE_FMT) : "recently";
        if (withinWindow(customer)) {
            whatsAppClient.sendButtons(phone,
                    "Your Tranché subscription has ended — your last delivery was *" + day + "*. "
                            + "Renew the same plan for more weeks of fresh bakes? 🥖",
                    List.of(new WhatsAppMessage.Button("renew_yes", "Renew same"),
                            new WhatsAppMessage.Button("renew_change", "Change plan")));
        } else {
            // subscription_renewal template should carry two quick-reply buttons (payloads renew_yes / renew_change).
            // Fall back to the plain template (the customer can type "renew") if the buttons aren't on it yet.
            SendOutcome outcome = whatsAppClient.sendTemplateWithButtons(phone, T_SUB_RENEWAL,
                    List.of(firstName(customer.getName()), day), List.of("renew_yes", "renew_change"));
            if (outcome != SendOutcome.SENT) {
                whatsAppClient.sendTemplate(phone, T_SUB_RENEWAL, List.of(firstName(customer.getName()), day));
            }
        }
    }

    /** Delivery pin request. In window: the chat prompt with its buttons; else the delivery_pin_request template. */
    public SendOutcome pinRequest(Customer customer, String inWindowBody, List<WhatsAppMessage.Button> buttons) {
        if (customer == null || customer.getPhone() == null || customer.getPhone().isBlank()) return SendOutcome.FAILED;
        String phone = customer.getPhone();
        if (withinWindow(customer)) return whatsAppClient.sendButtons(phone, inWindowBody, buttons);
        List<String> params = List.of(firstName(customer.getName()));
        // The template's "Not now" quick reply maps to the chat prompt's own skip button.
        SendOutcome outcome = whatsAppClient.sendTemplateWithButtons(phone, T_PIN_REQUEST, params, List.of("pin_skip"));
        return outcome == SendOutcome.SENT ? outcome : whatsAppClient.sendTemplate(phone, T_PIN_REQUEST, params);
    }

    /** Admin added account credit. Free-form in-window, else the account_credit_added template. */
    public SendOutcome creditAdded(Customer customer, java.math.BigDecimal added, java.math.BigDecimal balance) {
        if (customer == null || customer.getPhone() == null || customer.getPhone().isBlank()) return SendOutcome.FAILED;
        String amount = rupees(added), total = rupees(balance);
        if (withinWindow(customer)) {
            return whatsAppClient.sendText(customer.getPhone(), "Hi " + firstName(customer.getName()) + ", we've added *\u20b9"
                    + amount + "* to your Tranch\u00e9 account as credit. Your credit balance is now *\u20b9" + total + "*.\n\n"
                    + "It will be taken off your next order automatically when you check out at "
                    + "https://www.tranchebakery.in/breads.html");
        }
        return whatsAppClient.sendTemplate(customer.getPhone(), T_CREDIT_ADDED,
                List.of(firstName(customer.getName()), amount, total));
    }

    private static String rupees(java.math.BigDecimal value) {
        return value.stripTrailingZeros().scale() <= 0
                ? value.setScale(0, java.math.RoundingMode.UNNECESSARY).toPlainString()
                : value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private String phone(Order order) {
        return (order.getCustomer() != null) ? order.getCustomer().getPhone() : null;
    }

    private String ref(Order order) {
        return order.getOrderNumber() != null ? order.getOrderNumber() : "#" + order.getId();
    }

    private String deliveryDate(Order order) {
        return order.getDeliveryDate() != null ? order.getDeliveryDate().format(DATE_FMT) : "soon";
    }

    private String firstName(Order order) {
        return firstName(order.getCustomer() != null ? order.getCustomer().getName() : null);
    }

    private String firstName(String name) {
        if (name == null || name.isBlank() || name.trim().equalsIgnoreCase("unknown")) return "there";
        return name.trim().split("\\s+")[0];
    }

    // WhatsApp rejects template params containing newlines or 4+ consecutive spaces.
    private String clean(String s) {
        if (s == null) return "";
        return s.replaceAll("\\s+", " ").trim();
    }
}
