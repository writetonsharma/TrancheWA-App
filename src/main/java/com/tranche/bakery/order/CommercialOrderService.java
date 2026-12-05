package com.tranche.bakery.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.tranche.bakery.alert.AlertService;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.customer.PhoneNumbers;
import com.tranche.bakery.menu.MenuItem;
import com.tranche.bakery.menu.MenuItemRepository;
import com.tranche.bakery.payment.Payment;
import com.tranche.bakery.payment.PaymentRepository;
import com.tranche.bakery.payment.PaymentStatus;
import com.tranche.bakery.payment.QrCodeService;
import com.tranche.bakery.payment.RazorpayService;
import com.tranche.bakery.receipt.ReceiptPdfService;
import com.tranche.bakery.whatsapp.CustomerNotifier;
import com.tranche.bakery.whatsapp.SendOutcome;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Creates and manages manually-entered commercial / bulk orders that bypass the retail
 * WhatsApp flow: admin enters buyer + line items (unit price x qty) + delivery charge,
 * we generate a bill-of-supply invoice with a UPI QR, and on payment produce a receipt.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommercialOrderService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final MenuItemRepository menuItemRepository;
    private final CustomerRepository customerRepository;
    private final OrderNumberGenerator orderNumberGenerator;
    private final ReceiptPdfService receiptPdfService;
    private final QrCodeService qrCodeService;
    private final CapacityLock capacityLock;
    private final RazorpayService razorpayService;
    private final PaymentRepository paymentRepository;
    private final AlertService alertService;
    private final PlatformTransactionManager transactionManager;
    private final CustomerNotifier customerNotifier;

    static final Duration PAYMENT_LINK_VALIDITY = Duration.ofHours(24);

    @Value("${bakery.payment.upi-id}")
    private String upiId;

    @Value("${bakery.payment.upi-name}")
    private String upiName;

    @Value("${bakery.seller.individual.name:Naveen Sharma}")
    private String individualName;

    @Value("${bakery.seller.individual.registration-label:Udyam Reg. No}")
    private String individualRegLabel;

    @Value("${bakery.seller.individual.registration-number:UDYAM-HR-05-0208872}")
    private String individualRegNumber;

    @Value("${bakery.seller.individual.upi-id:9811843373@ptsbi}")
    private String individualUpiId;

    @Value("${bakery.seller.individual.upi-name:NAVEEN SHARMA}")
    private String individualUpiName;

    /**
     * One requested line: a menu item, the admin-entered unit price, the number of units, and whether it's a free gift.
     * {@code listUnitPrice} overrides the menu price the discount is measured against — gift hampers are quoted per
     * enquiry, so their list price is agreed on the call rather than taken from the catalogue.
     */
    public record Line(Long menuItemId, BigDecimal listUnitPrice, BigDecimal unitPrice,
                       int quantity, boolean complimentary) {}

    /** Flat, session-free projection for the commercial orders list (built inside the transaction). */
    public record CommercialOrderView(Long id, String invoiceNumber, String businessName,
                                      String customerName, String customerPhone, LocalDate deliveryDate,
                                      OrderStatus status, BigDecimal totalAmount, int itemCount,
                                      SellerProfileType sellerProfile, boolean notifyCustomer,
                                      String paymentLinkUrl, CommercialPaymentMethod paymentMethod) {}

    /** Razorpay-link invoice (the default payment method). */
    @Transactional
    public Order createInvoice(String name, String phone, String businessName,
                               LocalDate deliveryDate, String deliveryAddress, String notes,
                               BigDecimal deliveryCharge, SellerProfileType sellerProfile,
                               boolean notifyCustomer, List<Line> lines) {
        return createInvoice(name, phone, businessName, deliveryDate, deliveryAddress, notes, deliveryCharge,
                sellerProfile, CommercialPaymentMethod.RAZORPAY, notifyCustomer, lines);
    }

    @Transactional
    public Order createInvoice(String name, String phone, String businessName,
                               LocalDate deliveryDate, String deliveryAddress, String notes,
                               BigDecimal deliveryCharge, SellerProfileType sellerProfile,
                               CommercialPaymentMethod paymentMethod,
                               boolean notifyCustomer, List<Line> lines) {
                    capacityLock.acquire(); // before creating/updating the customer, not just before the order insert
        String normalizedPhone = PhoneNumbers.normalize(phone);
        Customer customer = customerRepository.findByPhone(normalizedPhone).orElse(null);
        if (customer == null) {
            customer = new Customer();
            customer.setPhone(normalizedPhone);
            customer.setName(name != null && !name.isBlank() ? name.trim() : "Commercial customer");
            customer = customerRepository.save(customer);
        } else if (name != null && !name.isBlank()
                && (customer.getName() == null || customer.getName().isBlank())) {
            customer.setName(name.trim());
            customer = customerRepository.save(customer);
        }

        Order order = new Order();
        order.setCustomer(customer);
        order.setSource(OrderSource.COMMERCIAL);
        order.setStatus(OrderStatus.INVOICED);
        order.setFulfillmentType(FulfillmentType.DELIVERY);
        order.setDeliveryDate(deliveryDate);
        order.setDeliveryAddress(deliveryAddress);
        order.setNotes(notes);
        order.setBusinessName(businessName != null && !businessName.isBlank() ? businessName.trim() : null);
        order.setDeliveryCharge(deliveryCharge != null ? deliveryCharge : BigDecimal.ZERO);
        order.setSellerProfile(sellerProfile != null ? sellerProfile : SellerProfileType.COMPANY);
        // Razorpay settles into the Tranché account, so an individual-seller invoice can only be paid by UPI QR.
        order.setPaymentMethod(order.getSellerProfile() == SellerProfileType.INDIVIDUAL || paymentMethod == CommercialPaymentMethod.UPI_QR
                ? CommercialPaymentMethod.UPI_QR : CommercialPaymentMethod.RAZORPAY);
        order.setNotifyCustomer(notifyCustomer);
        order = orderRepository.save(order); // persist to obtain the id used for the invoice number

        BigDecimal itemsTotal = BigDecimal.ZERO;
        List<OrderItem> items = new ArrayList<>();
        for (Line ln : lines) {
            if (ln == null || ln.menuItemId() == null || ln.quantity() <= 0) continue;
            MenuItem mi = menuItemRepository.findById(Objects.requireNonNull(ln.menuItemId())).orElse(null);
            if (mi == null) continue;
            boolean comp = ln.complimentary();
            if (!comp && ln.unitPrice() == null) continue; // a paid line needs a price
            BigDecimal unit = comp ? BigDecimal.ZERO.setScale(2) : ln.unitPrice().setScale(2, RoundingMode.HALF_UP);
            BigDecimal sub = unit.multiply(BigDecimal.valueOf(ln.quantity()));
            BigDecimal list = ln.listUnitPrice() != null && ln.listUnitPrice().signum() > 0
                    ? ln.listUnitPrice().setScale(2, RoundingMode.HALF_UP)
                    : mi.getPrice();
            OrderItem item = new OrderItem();
            item.setOrder(order);
            item.setMenuItem(mi);
            item.setQuantity(ln.quantity());
            item.setUnitPrice(unit);
            item.setListUnitPrice(list); // snapshot list price so the bill can show the discount / gift value
            if (comp) item.setNote("Complimentary");
            item.setSubtotal(sub);
            items.add(item);
            itemsTotal = itemsTotal.add(sub);
        }
        orderItemRepository.saveAll(items);

        order.setTotalAmount(itemsTotal.add(order.getDeliveryCharge()));
        order.setInvoiceNumber(
                orderNumberGenerator.generate(order.getId(), order.getCreatedAt()).replaceFirst("TRB-", "TRB-INV-"));
        order = orderRepository.save(order);
        log.info("Created commercial invoice {} (order {}) total {}",
                order.getInvoiceNumber(), order.getId(), order.getTotalAmount());
        return order;
    }

    /** Admin confirms payment received — order moves to CONFIRMED and joins the bake list (capacity not enforced). */
    @Transactional
    public void markPaid(Long orderId) {
        capacityLock.acquire();
        orderRepository.findById(Objects.requireNonNull(orderId)).ifPresent(order -> {
            if (order.getSource() != OrderSource.COMMERCIAL) return;
            boolean firstConfirmation = order.getStatus() == OrderStatus.INVOICED;
            order.setStatus(OrderStatus.CONFIRMED);
            if (order.getOrderNumber() == null) {
                order.setOrderNumber(orderNumberGenerator.generate(order.getId(), order.getCreatedAt()));
            }
            orderRepository.save(order);
            revokeLinkAfterCommit(order); // paid another way: the link must not take a second payment
            if (firstConfirmation && order.isNotifyCustomer()) {
                Long id = order.getId();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        sendConfirmation(id);
                    }
                });
            }
            log.info("Commercial invoice {} marked paid -> CONFIRMED", order.getInvoiceNumber());
        });
    }

    @Transactional
    public void cancel(Long orderId) {
        capacityLock.acquire();
        orderRepository.findById(Objects.requireNonNull(orderId)).ifPresent(order -> {
            if (order.getSource() != OrderSource.COMMERCIAL) return;
            order.setStatus(OrderStatus.CANCELLED);
            orderRepository.save(order);
            revokeLinkAfterCommit(order);
        });
    }

    /**
     * Returns a payable Razorpay link for an unpaid commercial invoice, re-using the current one while it is
     * still open. The webhook settles it via {@link #confirmGatewayPayment}.
     */
    @Transactional
    public String createPaymentLink(Long orderId) throws Exception {
        Order order = orderRepository.findById(Objects.requireNonNull(orderId)).orElse(null);
        if (order == null || order.getSource() != OrderSource.COMMERCIAL) {
            throw new IllegalStateException("Commercial order not found.");
        }
        if (order.getStatus() != OrderStatus.INVOICED) {
            throw new IllegalStateException("Only unpaid invoices can get a payment link.");
        }
        if (order.getSellerProfile() == SellerProfileType.INDIVIDUAL) {
            throw new IllegalStateException("Razorpay pays into the Tranch\u00e9 account, so individual-seller "
                    + "invoices must be paid by the UPI QR on the invoice.");
        }
        if (order.getPaymentMethod() == CommercialPaymentMethod.UPI_QR) {
            throw new IllegalStateException("This invoice is set to UPI QR payment — switch it to Razorpay first.");
        }
        BigDecimal amount = order.getTotalAmount();
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("The invoice total must be above zero.");
        }
        if (!razorpayService.isConfigured()) {
            throw new IllegalStateException("Razorpay is not configured on this server.");
        }

        Payment payment = paymentRepository.findByOrder(order).orElseGet(() -> {
            Payment p = new Payment();
            p.setOrder(order);
            return p;
        });
        if (payment.getGatewayLinkId() != null && payment.getStatus() == PaymentStatus.PENDING) {
            String state = razorpayService.fetchPaymentLink(payment.getGatewayLinkId()).status();
            if ("created".equals(state)) return payment.getGatewayLinkUrl();
            if ("paid".equals(state) || "partially_paid".equals(state)) {
                throw new IllegalStateException("The current link has already taken a payment \u2014 "
                        + "wait for the Razorpay confirmation alert instead of sending a new link.");
            }
            // expired or cancelled: fall through and issue a fresh link
        }

        String invoice = order.getInvoiceNumber() != null ? order.getInvoiceNumber() : "ORDER-" + order.getId();
        Customer customer = order.getCustomer();
        Instant expiresAt = Instant.now().plus(PAYMENT_LINK_VALIDITY);
        RazorpayService.PaymentLink link = razorpayService.createPaymentLink(amount,
                "Tranche Bakery invoice " + invoice,
                invoice + "-" + Instant.now().getEpochSecond(), // reference_id must be unique per link
                customer != null ? customer.getName() : null,
                customer != null ? customer.getPhone() : null,
                Map.of("kind", "COMMERCIAL", "orderId", String.valueOf(order.getId())),
                expiresAt);
        payment.setProvider("RAZORPAY");
        payment.setAmount(amount);
        payment.setGatewayLinkId(link.id());
        payment.setGatewayLinkUrl(link.shortUrl());
        payment.setGatewayLinkExpiresAt(LocalDateTime.ofInstant(expiresAt, ZoneId.systemDefault()));
        payment.setGatewayPaymentId(null);
        payment.setStatus(PaymentStatus.PENDING);
        paymentRepository.save(payment);
        log.info("Commercial invoice {} payment link {} created for {}", invoice, link.id(), amount);
        return link.shortUrl();
    }

    /** Creates (or re-uses) the link and has the bot send the invoice PDF with it; the customer then gets order updates and the receipt. */
    @Transactional
    public SendOutcome sendPaymentLink(Long orderId) throws Exception {
        String url = createPaymentLink(orderId);
        Order order = orderRepository.findById(Objects.requireNonNull(orderId)).orElseThrow();
        order.setNotifyCustomer(true);
        orderRepository.save(order);
        byte[] pdf = receiptPdfService.buildInvoice(order, order.getInvoiceNumber(), null, sellerLine(order),
                url, linkExpiry(order));
        return customerNotifier.invoiceWithPaymentLink(order, order.getInvoiceNumber(),
                money(order.getTotalAmount()), url, pdf, invoiceFilename(order));
    }

    public static String invoiceFilename(Order order) {
        return "Invoice-" + (order.getInvoiceNumber() != null ? order.getInvoiceNumber() : order.getId()) + ".pdf";
    }

    private LocalDateTime linkExpiry(Order order) {
        return paymentRepository.findByOrder(order).map(Payment::getGatewayLinkExpiresAt).orElse(null);
    }

    static String money(BigDecimal amount) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN"));
        f.setMinimumFractionDigits(amount.stripTrailingZeros().scale() > 0 ? 2 : 0);
        f.setMaximumFractionDigits(2);
        return f.format(amount);
    }

    /** Payment confirmed: receipt + confirmation to the customer. Best-effort, never undoes the confirmation. */
    private void sendConfirmation(Long orderId) {
        try {
            TransactionTemplate scope = new TransactionTemplate(Objects.requireNonNull(transactionManager));
            scope.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            scope.setReadOnly(true);
            scope.executeWithoutResult(status -> orderRepository.findById(Objects.requireNonNull(orderId))
                    .filter(Order::isNotifyCustomer)
                    .ifPresent(o -> customerNotifier.orderConfirmed(o, sellerLine(o))));
        } catch (Exception e) {
            log.warn("Commercial order {} confirmation message failed: {}", orderId, e.getMessage());
        }
    }

    /** Settles a commercial invoice from a signature-verified Razorpay webhook. Alerts go out after commit. */
    public void confirmGatewayPayment(long orderId, String paymentId, String linkId, BigDecimal paidAmount) {
        List<Runnable> alerts = new ArrayList<>();
        new TransactionTemplate(Objects.requireNonNull(transactionManager)).executeWithoutResult(
                status -> settleGatewayPayment(orderId, paymentId, linkId, paidAmount, alerts));
        alerts.forEach(Runnable::run);
    }

    private void settleGatewayPayment(long orderId, String paymentId, String linkId, BigDecimal paid,
                                      List<Runnable> alerts) {
        capacityLock.acquire();
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getSource() != OrderSource.COMMERCIAL) {
            alerts.add(() -> alertService.raise("PAYMENT_UNKNOWN_ORDER",
                    "Razorpay payment " + paymentId + " of " + paid + " names commercial order " + orderId
                            + ", which does not exist. Reconcile manually.", null, null));
            return;
        }
        String phone = order.getCustomer() != null ? order.getCustomer().getPhone() : null;
        String invoice = order.getInvoiceNumber();
        Payment payment = paymentRepository.findByOrder(order).orElse(null);
        if (payment == null || payment.getGatewayLinkId() == null || !payment.getGatewayLinkId().equals(linkId)) {
            alerts.add(() -> alertService.raise("PAYMENT_UNROUTABLE",
                    "Razorpay payment " + paymentId + " of " + paid + " on link " + linkId
                            + " is not the current link for invoice " + invoice + ". Reconcile manually.",
                    orderId, phone));
            return;
        }
        String prior = payment.getGatewayPaymentId();
        if (prior != null) {
            if (!prior.equals(paymentId)) {
                alerts.add(() -> alertService.raise("PAYMENT_DUPLICATE_CHARGE",
                        "Invoice " + invoice + " was already paid by " + prior + ", but Razorpay payment "
                                + paymentId + " of " + paid + " also arrived. Refund required.", orderId, phone));
            }
            return; // same payment id: a webhook retry
        }
        payment.setGatewayPaymentId(paymentId);

        if (order.getStatus() != OrderStatus.INVOICED) {
            payment.setStatus(PaymentStatus.REVIEW_REQUIRED);
            paymentRepository.save(payment);
            OrderStatus current = order.getStatus();
            alerts.add(() -> alertService.raise("PAYMENT_FOR_INACTIVE_ORDER",
                    "Invoice " + invoice + " is " + current + " but Razorpay payment " + paymentId + " of " + paid
                            + " arrived. If it was already paid another way, refund one of them.", orderId, phone));
            return;
        }
        BigDecimal expected = payment.getAmount();
        if (paid == null || expected == null || paid.compareTo(expected) != 0) {
            payment.setStatus(PaymentStatus.REVIEW_REQUIRED);
            paymentRepository.save(payment);
            alerts.add(() -> alertService.raise("PAYMENT_AMOUNT_MISMATCH",
                    "Invoice " + invoice + ": paid " + paid + " but expected " + expected + " (Razorpay payment "
                            + paymentId + "). Not confirmed \u2014 check it and use Mark paid if it is fine.",
                    orderId, phone));
            return;
        }

        payment.setStatus(PaymentStatus.GATEWAY_CAPTURED);
        paymentRepository.save(payment);
        order.setStatus(OrderStatus.CONFIRMED);
        if (order.getOrderNumber() == null) {
            order.setOrderNumber(orderNumberGenerator.generate(order.getId(), order.getCreatedAt()));
        }
        orderRepository.save(order);
        Customer c = order.getCustomer();
        String buyer = (c != null && c.getName() != null ? c.getName() : "Customer")
                + (order.getBusinessName() != null ? " (" + order.getBusinessName() + ")" : "");
        String delivery = order.getDeliveryDate() != null ? " for " + order.getDeliveryDate() : "";
        String receipt = order.isNotifyCustomer()
                ? "the receipt is being sent to the customer on WhatsApp."
                : "customer updates are OFF, so download the receipt from Commercial orders and send it.";
        alerts.add(() -> alertService.raise("COMMERCIAL_PAID",
                "Invoice " + invoice + " paid \u20b9" + paid + " via Razorpay by " + buyer + delivery
                        + ". Confirmed and on the bake list; " + receipt,
                orderId, phone));
        if (order.isNotifyCustomer()) alerts.add(() -> sendConfirmation(orderId));
        log.info("Commercial invoice {} settled by Razorpay payment {}", invoice, paymentId);
    }

    /**
     * Switches how an unpaid invoice is paid. Moving to UPI QR cancels any open Razorpay link so the customer is
     * never offered two ways to pay; individual-seller invoices stay on UPI QR.
     */
    @Transactional
    public void changePaymentMethod(Long orderId, CommercialPaymentMethod method) {
        Order order = orderRepository.findById(Objects.requireNonNull(orderId)).orElse(null);
        if (order == null || order.getSource() != OrderSource.COMMERCIAL) {
            throw new IllegalStateException("Commercial order not found.");
        }
        if (order.getStatus() != OrderStatus.INVOICED) {
            throw new IllegalStateException("Only unpaid invoices can change payment method.");
        }
        if (method == CommercialPaymentMethod.RAZORPAY && order.getSellerProfile() == SellerProfileType.INDIVIDUAL) {
            throw new IllegalStateException("Razorpay pays into the Tranch\u00e9 account, so individual-seller "
                    + "invoices must be paid by the UPI QR on the invoice.");
        }
        if (method == null || order.getPaymentMethod() == method) return;
        if (method == CommercialPaymentMethod.UPI_QR) revokeLinkAfterCommit(order);
        order.setPaymentMethod(method);
        orderRepository.save(order);
        log.info("Commercial invoice {} payment method -> {}", order.getInvoiceNumber(), method);
    }

    /** Best-effort: a paid or expired link cannot be cancelled, and the webhook alerts on any late payment. */
    private void revokeLinkAfterCommit(Order order) {
        Payment payment = paymentRepository.findByOrder(order).orElse(null);
        if (payment == null || payment.getGatewayLinkId() == null || payment.getStatus() != PaymentStatus.PENDING) {
            return;
        }
        String linkId = payment.getGatewayLinkId();
        payment.setStatus(PaymentStatus.FAILED);
        paymentRepository.save(payment);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    razorpayService.cancelPaymentLink(linkId);
                } catch (Exception e) {
                    log.warn("Could not cancel commercial payment link {}: {}", linkId, e.getMessage());
                }
            }
        });
    }

    /**
     * Unpaid Razorpay-method invoices carry the link (created or re-used here) as the only way to pay; UPI QR
     * invoices (always the case for individual-seller ones) carry the QR. If the gateway is unavailable the QR
     * is the fallback.
     */
    @Transactional
    public byte[] invoicePdf(Long orderId) {
        Order order = orderRepository.findById(Objects.requireNonNull(orderId)).orElse(null);
        if (order == null || order.getSource() != OrderSource.COMMERCIAL) return null;
        BigDecimal amount = order.getTotalAmount();
        boolean individual = order.getSellerProfile() == SellerProfileType.INDIVIDUAL;
        boolean payable = amount != null && amount.signum() > 0;
        if (!individual && order.getPaymentMethod() == CommercialPaymentMethod.RAZORPAY && payable
                && order.getStatus() == OrderStatus.INVOICED && razorpayService.isConfigured()) {
            try {
                String url = createPaymentLink(orderId);
                return receiptPdfService.buildInvoice(order, order.getInvoiceNumber(), null, sellerLine(order),
                        url, linkExpiry(order));
            } catch (IllegalStateException e) {
                // e.g. the current link already took a payment: never offer a second way to pay
                log.warn("Invoice {}: {}", order.getInvoiceNumber(), e.getMessage());
                return receiptPdfService.buildInvoice(order, order.getInvoiceNumber(), null, sellerLine(order));
            } catch (Exception e) {
                log.warn("Invoice {}: no payment link ({}); falling back to the UPI QR",
                        order.getInvoiceNumber(), e.getMessage());
            }
        }
        byte[] qr = null;
        if (payable) {
            String note = ("Invoice " + (order.getInvoiceNumber() != null ? order.getInvoiceNumber() : order.getId()))
                    .replaceAll("[^A-Za-z0-9 ]", " ");
            qr = qrCodeService.generateUpiQrPng(
                    individual ? individualUpiId : upiId,
                    individual ? individualUpiName : upiName,
                    amount, note);
        }
        return receiptPdfService.buildInvoice(order, order.getInvoiceNumber(), qr, sellerLine(order));
    }

    @Transactional(readOnly = true)
    public byte[] receiptPdf(Long orderId) {
        Order order = orderRepository.findById(Objects.requireNonNull(orderId)).orElse(null);
        if (order == null || order.getSource() != OrderSource.COMMERCIAL) return null;
        return receiptPdfService.build(order, sellerLine(order));
    }

    /** "Seller / Billed by" line for the individual identity; null for the company (default) profile. */
    private String sellerLine(Order order) {
        if (order.getSellerProfile() != SellerProfileType.INDIVIDUAL) return null;
        return "Seller: " + individualName + "  \u00b7  " + individualRegLabel + ": " + individualRegNumber;
    }

    @Transactional(readOnly = true)
    public List<CommercialOrderView> listCommercial() {
        List<Order> orders = orderRepository.findAllBySourceOrderByCreatedAtDesc(OrderSource.COMMERCIAL);
        List<CommercialOrderView> views = new ArrayList<>();
        for (Order o : orders) {
            Customer c = o.getCustomer();
            int count = orderItemRepository.findAllByOrderId(o.getId()).size();
            String linkUrl = o.getStatus() != OrderStatus.INVOICED ? null
                    : paymentRepository.findByOrder(o)
                            .filter(p -> p.getStatus() == PaymentStatus.PENDING)
                            .map(Payment::getGatewayLinkUrl).orElse(null);
            views.add(new CommercialOrderView(o.getId(), o.getInvoiceNumber(), o.getBusinessName(),
                    c != null ? c.getName() : null, c != null ? c.getPhone() : null,
                    o.getDeliveryDate(), o.getStatus(), o.getTotalAmount(), count, o.getSellerProfile(),
                    o.isNotifyCustomer(), linkUrl, o.getPaymentMethod()));
        }
        return views;
    }

    @Transactional(readOnly = true)
    public Order find(Long orderId) {
        return orderRepository.findById(Objects.requireNonNull(orderId)).orElse(null);
    }
}
