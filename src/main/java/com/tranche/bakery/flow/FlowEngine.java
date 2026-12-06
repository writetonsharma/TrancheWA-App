package com.tranche.bakery.flow;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.time.format.TextStyle;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.tranche.bakery.conversation.ConversationRepository;
import com.tranche.bakery.conversation.WhatsappConversation;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.feedback.FeedbackService;
import com.tranche.bakery.marketing.MarketingService;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.CapacityReservationException;
import com.tranche.bakery.order.OrderService;
import com.tranche.bakery.payment.RazorpayService;
import com.tranche.bakery.payment.PaymentLinkRevocations;
import com.tranche.bakery.payment.PostTransactionEffects;
import com.tranche.bakery.subscription.Subscription;
import com.tranche.bakery.subscription.SubscriptionRepository;
import com.tranche.bakery.subscription.SubscriptionService;
import com.tranche.bakery.subscription.SubscriptionStatus;
import com.tranche.bakery.whatsapp.WhatsAppClient;
import com.tranche.bakery.whatsapp.WhatsAppMessage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class FlowEngine {

    private static final Set<String> SUPPORTED_TYPES = Set.of("text", "interactive", "image", "location", "button");

    // Matches a message that starts with the word "hi" (case-insensitive), optionally
    // followed by more text — e.g. "hi", "Hi there", "Hi TRANCHÉ, I want to order the milk buns".
    // The word boundary prevents false matches like "high" or "Hitech City".
    private static final Pattern GREETING_PATTERN =
            Pattern.compile("hi\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    // "subscribe" (optionally followed by more text) opens the self-serve subscription flow.
    private static final Pattern SUBSCRIBE_PATTERN =
            Pattern.compile("subscribe\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    // "renew" opens the renewal offer for a customer whose subscription has ended.
    private static final Pattern RENEW_PATTERN =
            Pattern.compile("renew\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    // Legacy website "Message us" deep-links (and older saved links) prefill this exact
    // phrase. It routes the customer to the contact handoff instead of the order menu.
    private static final Pattern CONTACT_PATTERN =
            Pattern.compile("i have a question for the bakery\\.?", Pattern.CASE_INSENSITIVE);

    // States where the customer has no in-progress order, so the contact shortcut may safely take over.
    private static final Set<String> RESTING_STATES = Set.of("IDLE", "MAIN_MENU");

    // With chat ordering off, WhatsApp only shows status/info, takes pins, collects feedback and
    // lets payments already in flight finish. Every other state answers with the website link.
    private static final Set<String> READ_ONLY_STATES = Set.of(
            "IDLE", "MAIN_MENU", "INFO_MENU", "HOURS_INFO", "ORDER_STATUS", "ABOUT", "VIEW_MENU",
            "PIN_UPDATE", "PIN_UPDATE_SAVED", "MESSAGE_CONTACT", "FEEDBACK_REVIEW", "FEEDBACK_DETAIL",
            "ORDER_MOVED", "PAYMENT_PENDING", "PAYMENT_RECEIVED", "SUB_PAYMENT", "LATE_PAYMENT_DATE",
            "PAYMENT_ORDER_SELECT");
    private static final String ORDER_MOVED = "ORDER_MOVED";

    // Appended when a mid-order customer types something unexpected, so the way to reach
    // a person (or restart) is always one tap away without disrupting the current step.
    private static final String HELP_HINT =
            "\n\n_Have a question? Send *hi*, then tap *Message Us* to reach a person._";

    private final FlowLoader flowLoader;
    private final DataSourceResolver dataSourceResolver;
    private final ConversationRepository conversationRepository;
    private final WhatsAppClient whatsAppClient;
    private final OrderService orderService;
    private final SubscriptionService subscriptionService;
    private final SubscriptionRepository subscriptionRepository;
    private final RazorpayService razorpayService;
    private final FeedbackService feedbackService;
    private final MarketingService marketingService;
    private final List<FlowAction> actions;
    private final PlatformTransactionManager transactionManager;
    private final PaymentLinkRevocations revocations;

    @Value("${bakery.whatsapp.ordering.enabled:false}")
    private boolean orderingEnabled;

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void handle(Customer customer, WhatsappConversation conversation,
                       String messageType, String input, JsonNode rawMessage) {
        PostTransactionEffects.run(() -> handleOutsideTransaction(
            customer, conversation, messageType, input, rawMessage));
        }

        private void handleOutsideTransaction(Customer customer, WhatsappConversation conversation,
                          String messageType, String input, JsonNode rawMessage) {
        // Own the complete flow transaction here, not in ConversationService. Recovery must run
        // AFTER rollback: catching inside a participating @Transactional action leaves rollback-only
        // set, and must never advance to PAYMENT_PENDING or dispatch a payment for a rejected cart.
        TransactionTemplate transaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        List<Runnable> postCommit = new ArrayList<>();
        try {
            transaction.executeWithoutResult(status ->
                    handleInTransaction(customer, conversation, messageType, input, rawMessage, postCommit));
        } catch (CapacityReservationException | PessimisticLockingFailureException ex) {
            postCommit.clear();
            log.info("Order reservation rejected for customer {}: {}", customer.getId(), ex.getMessage());
            transaction.executeWithoutResult(status -> {
                WhatsappConversation saved = conversationRepository.findById(Objects.requireNonNull(conversation.getId())).orElseThrow();
                conversation.setState(saved.getState());
                conversation.setContext(saved.getContext() == null ? new HashMap<>() : new HashMap<>(saved.getContext()));
                if (ex instanceof CapacityReservationException rejection
                        && ("FULLY_BOOKED".equals(rejection.getMessage())
                            || "INVALID_DELIVERY_DATE".equals(rejection.getMessage()))) {
                    whatsAppClient.sendText(customer.getPhone(),
                            "That delivery date can no longer take this order. Your cart is unchanged. "
                                    + "Please choose another morning below.");
                        String dateState = "LATE_PAYMENT_DATE".equals(saved.getState())
                            ? "LATE_PAYMENT_DATE" : "ORDER_SELECT_DATE";
                        enterState(customer, conversation, dateState, "", "text", null, postCommit);
                } else {
                    whatsAppClient.sendText(customer.getPhone(),
                            "We couldn't reserve your order. No payment was created. "
                                    + "Please try again, or send *hi* to start a fresh order.");
                }
            });
        }
        // Not an afterCommit synchronization: execute() must finish resource cleanup first.
        // The conversation's PAYMENT_PENDING + orderId is the durable retry point; payment
        // dispatch persists/reuses its payment before exposing it to the customer.
        // NOT_SUPPORTED also keeps any caller transaction suspended throughout dispatch.
        revocations.retryPending();
        for (Runnable effect : postCommit) effect.run();
    }

    private void handleInTransaction(Customer customer, WhatsappConversation conversation,
                                     String messageType, String input, JsonNode rawMessage,
                                     List<Runnable> postCommit) {

        String phone = customer.getPhone();

        if (!SUPPORTED_TYPES.contains(messageType)) {
            log.debug("Unsupported message type={} from {}", messageType, phone);
            whatsAppClient.sendText(phone,
                    "Please send a text message or use the available buttons.\nSend *hi* to return to the main menu.");
            return;
        }

        // Global greeting — "hi" (optionally followed by more text) cancels draft, resets conversation
        if (GREETING_PATTERN.matcher(input.trim()).matches()) {
            enterGreeting(customer, conversation, input, messageType, rawMessage, postCommit);
            return;
        }

        // Global contact shortcut — catches legacy/saved website "Message us" links and hands
        // the customer the human contact number (MESSAGE_CONTACT) instead of the order menu.
        // Only fires from a resting point (idle / main menu); if the customer is mid-order,
        // the phrase falls through to normal handling so their in-progress order is never wiped.
        if (CONTACT_PATTERN.matcher(input.trim()).matches() && isAtRestingPoint(conversation)) {
            conversation.setContext(new HashMap<>());
            enterState(customer, conversation, "MESSAGE_CONTACT", input, messageType, rawMessage, postCommit);
            return;
        }

        // Global subscribe shortcut — opens the self-serve subscription flow (open to all customers;
        // the plan list shows F&F plans to F&F and public plans to everyone else).
        if (SUBSCRIBE_PATTERN.matcher(input.trim()).matches() && isAtRestingPoint(conversation)) {
            conversation.setContext(new HashMap<>());
            enterState(customer, conversation, "SUB_START", input, messageType, rawMessage, postCommit);
            return;
        }

        // Global cancel_<id> — cancels a specific order regardless of conversation state
        if (input.trim().matches("cancel_\\d+")) {
            long targetId = Long.parseLong(input.trim().substring("cancel_".length()));
            boolean cancelled = orderService.cancelByIdForCustomer(targetId, customer.getId());
            if (cancelled) {
                conversation.setContext(new HashMap<>());
                conversationRepository.save(conversation);
                whatsAppClient.sendText(phone,
                        "\u2705 Order cancelled.\n\nOrder anytime at https://tranchebakery.in/breads.html \uD83E\uDD56");
                enterState(customer, conversation, "IDLE", input, messageType, rawMessage, postCommit);
            } else {
                whatsAppClient.sendText(phone,
                        "This order can no longer be cancelled — it may have already been confirmed or delivered. " +
                        "Send *hi* to return to the main menu.");
            }
            return;
        }

        // Global paynow_<id> ? re-surface the QR for a specific unpaid order, regardless of
        // conversation state. Lets a customer who dismissed the QR pay from the order-status
        // screen without hunting for the old image.
        if (input.trim().matches("paynow_\\d+")) {
            long targetId = Long.parseLong(input.trim().substring("paynow_".length()));
            Order payable = orderService.findPayableForCustomer(targetId, customer.getId()).orElse(null);
            if (payable != null) {
                Map<String, Object> payCtx = new HashMap<>();
                payCtx.put("orderId", payable.getId().toString());
                conversation.setContext(payCtx);
                enterState(customer, conversation, "PAYMENT_PENDING", input, messageType, rawMessage, postCommit);
            } else {
                whatsAppClient.sendText(phone,
                        "This order can no longer be paid \u2014 it may already be confirmed or cancelled. " +
                        "Send *hi* to return to the main menu.");
            }
            return;
        }

        // Global subcancel_<id> — cancel a pending/active subscription from the status screen.
        if (input.trim().matches("subcancel_\\d+")) {
            long targetId = Long.parseLong(input.trim().substring("subcancel_".length()));
            boolean cancelled = subscriptionService.cancelForCustomer(targetId, customer.getId());
            whatsAppClient.sendText(phone, cancelled
                    ? "Your subscription has been cancelled. Send *hi* whenever you'd like to start again. 🥖"
                    : "That subscription can no longer be cancelled. Send *hi* to return to the main menu.");
            conversation.setContext(new HashMap<>());
            enterState(customer, conversation, "IDLE", input, messageType, rawMessage, postCommit);
            return;
        }

        // Global subpay_<id> — re-surface the QR for a pending subscription.
        if (input.trim().matches("subpay_\\d+")) {
            long targetId = Long.parseLong(input.trim().substring("subpay_".length()));
            Subscription sub = subscriptionRepository.findById(targetId)
                    .filter(s -> s.getCustomer().getId().equals(customer.getId()))
                    .filter(s -> s.getStatus() == SubscriptionStatus.PENDING_PAYMENT)
                    .orElse(null);
            if (sub != null) {
                Map<String, Object> subCtx = new HashMap<>();
                subCtx.put("subId", sub.getId().toString());
                conversation.setContext(subCtx);
                enterState(customer, conversation, "SUB_PAYMENT", input, messageType, rawMessage, postCommit);
            } else {
                whatsAppClient.sendText(phone,
                        "This subscription can no longer be paid. Send *hi* to return to the main menu.");
            }
            return;
        }

        // Renewal "Renew" button (renew_yes) from the end-of-subscription offer — clone the customer's
        // last subscription into a fresh cycle and go straight to payment. Arrives in any state (often an
        // out-of-window template reply at IDLE), so handle globally like the feedback buttons.
        if (input.trim().matches("renew_yes")) {
            if (!orderingEnabled) {
                enterState(customer, conversation, ORDER_MOVED, input, messageType, rawMessage, postCommit);
                return;
            }
            Optional<Subscription> renewed = subscriptionService.renewFrom(customer);
            if (renewed.isPresent()) {
                Map<String, Object> subCtx = new HashMap<>();
                subCtx.put("subId", renewed.get().getId().toString());
                conversation.setContext(subCtx);
                enterState(customer, conversation, "SUB_PAYMENT", input, messageType, rawMessage, postCommit);
            } else {
                // Can't clone (plan retired, item discontinued, or one already in progress) — pick fresh.
                conversation.setContext(new HashMap<>());
                enterState(customer, conversation, "SUB_START", input, messageType, rawMessage, postCommit);
            }
            return;
        }
        // Renewal "Change plan" button (renew_change) — run the normal subscribe flow.
        if (input.trim().matches("renew_change")) {
            conversation.setContext(new HashMap<>());
            enterState(customer, conversation, "SUB_START", input, messageType, rawMessage, postCommit);
            return;
        }
        // Typed "renew" — present the Renew-same / Change-plan offer for the last subscription.
        if (RENEW_PATTERN.matcher(input.trim()).matches() && isAtRestingPoint(conversation)) {
            if (!orderingEnabled) {
                enterState(customer, conversation, ORDER_MOVED, input, messageType, rawMessage, postCommit);
                return;
            }
            Subscription last = subscriptionRepository.findAllByCustomerIdOrderByCreatedAtDesc(customer.getId())
                    .stream().findFirst().orElse(null);
            if (last == null) {
                conversation.setContext(new HashMap<>());
                enterState(customer, conversation, "SUB_START", input, messageType, rawMessage, postCommit);
            } else {
                String day = last.getDeliveryDay().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
                whatsAppClient.sendButtons(phone,
                        "Renew your *" + last.getPlanName() + "* subscription (delivered on *" + day + "s*)?",
                        List.of(new WhatsAppMessage.Button("renew_yes", "Renew same"),
                                new WhatsAppMessage.Button("renew_change", "Change plan")));
            }
            return;
        }

        // Delivery feedback buttons (from the "delivered" message). These can arrive in any state —
        // often as an out-of-window template reply while the customer is at IDLE — so handle globally.
        if (input.trim().matches("fbgood(_\\d+)?")) {
            feedbackService.save(customer, "Delivery feedback: 🙂 Loved it");
            enterState(customer, conversation, "FEEDBACK_REVIEW", input, messageType, rawMessage, postCommit);
            return;
        }
        if (input.trim().matches("fbbad(_\\d+)?")) {
            feedbackService.save(customer, "Delivery feedback: 🙁 Could be better");
            enterState(customer, conversation, "FEEDBACK_DETAIL", input, messageType, rawMessage, postCommit);
            return;
        }
        // Marketing opt-out — the "Stop promotions" button (payload stop_promotions) or a typed STOP/UNSUBSCRIBE.
        if (input.trim().matches("(?i)stop_promotions|stop|unsubscribe|stop promotions")) {
            marketingService.optOut(customer);
            whatsAppClient.sendText(phone,
                    "Done — you won't get promotional messages from us anymore. You'll still get updates about your "
                            + "orders. Order anytime at https://tranchebakery.in/breads.html \uD83E\uDD56");
            return;
        }

        // Marketing "Order now" button (payload order_now) — jump straight into placing an order.
        if (input.trim().matches("order_now")) {
            orderService.cancelDraftIfExists(customer);
            conversation.setContext(new HashMap<>());
            String next = (customer.getName() == null || customer.getName().isBlank()) ? "NAME_COLLECT" : "ORDER_SELECT_CATEGORY";
            enterState(customer, conversation, next, input, messageType, rawMessage, postCommit);
            return;
        }
        // In gateway mode the webhook confirms payment, so a screenshot proves nothing and must not
        // open a review item. Re-surface the live link instead — it is the only way to pay.
        if ("image".equals(messageType) && razorpayService.isGatewayMode()) {
            Order awaiting = orderService.findAwaitingPayment(customer.getId()).orElse(null);
            if (awaiting != null) {
                whatsAppClient.sendText(phone,
                        "Thanks! No screenshot needed \u2014 your order confirms by itself the moment payment goes "
                                + "through. If you haven't paid yet, use the link below. \uD83E\uDD56");
                Map<String, Object> payCtx = new HashMap<>();
                payCtx.put("orderId", awaiting.getId().toString());
                conversation.setContext(payCtx);
                enterState(customer, conversation, "PAYMENT_PENDING", input, messageType, rawMessage, postCommit);
                return;
            }
        }

        // Global late-payment recovery: an image arrives but there is no active order awaiting
        // payment. This happens when the customer's order was cancelled at the 5 PM cutoff yet they
        // still pay against the old QR afterwards. Offer to revive that order on a valid bake day.
        if ("image".equals(messageType) && !orderService.hasPendingPayment(customer.getId())) {
            Order revivable = orderService.findRevivableLatePayment(customer.getId()).orElse(null);
            if (revivable != null) {
                String mediaId = rawMessage.path("image").path("id").asText(null);
                if (mediaId != null) {
                    Map<String, Object> recoveryCtx = new HashMap<>();
                    recoveryCtx.put("orderId", revivable.getId().toString());
                    recoveryCtx.put("lateScreenshotMediaId", mediaId);
                    conversation.setContext(recoveryCtx);
                    enterState(customer, conversation, "LATE_PAYMENT_DATE", input, messageType, rawMessage, postCommit);
                    return;
                }
            }
        }

        String currentStateName = conversation.getState();
        if (!orderingEnabled) {
            // A customer caught mid-way through a chat order gets the website link instead.
            if (currentStateName != null && !READ_ONLY_STATES.contains(currentStateName)) {
                orderService.cancelDraftIfExists(customer);
                conversation.setContext(new HashMap<>());
                enterState(customer, conversation, ORDER_MOVED, input, messageType, rawMessage, postCommit);
                return;
            }
            // A pin shared out of the blue is still the way customers set their delivery location.
            if ("location".equals(messageType) && isAtRestingPoint(conversation)) {
                currentStateName = "PIN_UPDATE";
                conversation.setState(currentStateName);
            }
        }
        StateConfig stateConfig = flowLoader.getState(currentStateName);

        if (stateConfig == null) {
            log.warn("Unknown state '{}' for customer {}, resetting", currentStateName, phone);
            enterState(customer, conversation, "MAIN_MENU", input, messageType, rawMessage, postCommit);
            return;
        }

        TransitionConfig transition = findTransition(stateConfig, input, messageType);

        if (transition == null) {
            // A customer at a resting point (IDLE / MAIN_MENU) who sends anything we don't
            // recognise is simply starting over — greet them and show the menu instead of
            // making them discover the exact word "hi".
            if (isAtRestingPoint(conversation)) {
                enterGreeting(customer, conversation, input, messageType, rawMessage, postCommit);
                return;
            }
            if (stateConfig.getDefaultResponse() != null) {
                whatsAppClient.sendText(phone, stateConfig.getDefaultResponse() + helpHintFor(conversation));
            }
            resendCurrentState(phone, customer, stateConfig, conversation, postCommit);
            return;
        }

        // Error transition — send message and stay in current state
        if (transition.getErrorMessage() != null) {
            whatsAppClient.sendText(phone, transition.getErrorMessage() + helpHintFor(conversation));
            resendCurrentState(phone, customer, stateConfig, conversation, postCommit);
            return;
        }

        // Save context key from input
        if (transition.getSaveContext() != null) {
            Map<String, Object> ctx = conversation.getContext() != null
                    ? new HashMap<>(conversation.getContext()) : new HashMap<>();
            ctx.put(transition.getSaveContext(), input);
            conversation.setContext(ctx);
        }

        ActionContext actionCtx = buildActionContext(customer, conversation, input, messageType, rawMessage, postCommit);

        String nextStateName = transition.getNextState();

        // Execute transition action; allow it to override the destination state
        if (transition.getAction() != null) {
            executeAction(transition.getAction(), actionCtx);
            if (actionCtx.getRedirectState() != null) {
                nextStateName = actionCtx.getRedirectState();
            }
        }

        enterState(customer, conversation, nextStateName, input, messageType, rawMessage, postCommit);
    }

    private boolean isAtRestingPoint(WhatsappConversation conversation) {
        String state = conversation.getState();
        return state == null || RESTING_STATES.contains(state);
    }

    // Starts a fresh session: cancel any draft, clear context and show the menu — first-timers
    // give their name first. Used for an explicit "hi" and for any stray text at a resting point.
    // Delivery area/pincode is not gated; address + pinned location are taken at checkout.
    private void enterGreeting(Customer customer, WhatsappConversation conversation,
                               String input, String messageType, JsonNode rawMessage, List<Runnable> postCommit) {
        orderService.cancelDraftIfExists(customer);
        conversation.setContext(new HashMap<>());
        boolean askName = orderingEnabled && (customer.getName() == null || customer.getName().isBlank());
        enterState(customer, conversation, askName ? "NAME_COLLECT" : "MAIN_MENU", input, messageType, rawMessage, postCommit);
    }

    // Only nudges customers who are mid-order; at a resting point (IDLE/MAIN_MENU)
    // the "Message Us" option is already on screen, so the hint would be noise.
    private String helpHintFor(WhatsappConversation conversation) {
        return isAtRestingPoint(conversation) ? "" : HELP_HINT;
    }

    /**
     * Transitions conversation to the given state, runs its entry action (with redirect support),
     * sends its entry message, and follows any auto-transition.
     */
    private void enterState(Customer customer, WhatsappConversation conversation,
                            String stateName, String input, String messageType, JsonNode rawMessage,
                            List<Runnable> postCommit) {
        if (!orderingEnabled && !READ_ONLY_STATES.contains(stateName)) {
            orderService.cancelDraftIfExists(customer);
            conversation.setContext(new HashMap<>());
            stateName = ORDER_MOVED;
        }
        conversation.setState(stateName);
        conversationRepository.save(conversation);

        StateConfig state = flowLoader.getState(stateName);
        if (state == null) return;

        String phone = customer.getPhone();
        ActionContext ctx = buildActionContext(customer, conversation, input, messageType, rawMessage, postCommit);

        if (state.getEntryAction() != null) {
            executeAction(state.getEntryAction(), ctx);
            if (ctx.getRedirectState() != null) {
                enterState(customer, conversation, ctx.getRedirectState(), input, messageType, rawMessage, postCommit);
                return;
            }
        }

        if (state.getEntryMessage() != null) {
            sendEntryMessage(phone, state, conversation.getContext(), customer);
        }

        if (state.getAutoTransition() != null) {
            enterState(customer, conversation, state.getAutoTransition(), input, messageType, rawMessage, postCommit);
        }
    }

    private void resendCurrentState(String phone, Customer customer,
                                    StateConfig stateConfig, WhatsappConversation conversation, List<Runnable> postCommit) {
        if (stateConfig.getEntryAction() != null) {
            executeAction(stateConfig.getEntryAction(),
                    buildActionContext(customer, conversation, "", "", null, postCommit));
        } else if (stateConfig.getEntryMessage() != null) {
            sendEntryMessage(phone, stateConfig, conversation.getContext(), customer);
        }
    }

    private void sendEntryMessage(String phone, StateConfig state, Map<String, Object> context, Customer customer) {
        MessageConfig msg = state.getEntryMessage();
        String body = personalize(msg.getBody(), customer);
        switch (msg.getType()) {
            case "text" -> whatsAppClient.sendText(phone, body);
            case "buttons" -> whatsAppClient.sendButtons(phone, body,
                    msg.getButtons().stream()
                            .map(b -> new WhatsAppMessage.Button(b.getId(), b.getTitle()))
                            .toList());
            case "list" -> {
                List<WhatsAppMessage.Section> sections = msg.getDataSource() != null
                        ? dataSourceResolver.resolve(msg.getDataSource(), context, customer)
                        : List.of();
                if (sections.isEmpty() || sections.stream().allMatch(s -> s.getRows().isEmpty())) {
                    whatsAppClient.sendText(phone,
                            "Nothing is available right now. Send *hi* to return to the main menu.");
                    return;
                }
                whatsAppClient.sendList(phone, body, msg.getButtonLabel(), sections);
            }
        }
    }

    // Resolves the {greeting} token. Friends & Family (any live pricing override) get a warm
    // F&F line; a returning customer with a saved name gets a personal welcome-back; otherwise
    // the neutral brand welcome is used.
    private String personalize(String body, Customer customer) {
        if (body == null || !body.contains("{greeting}")) return body;
        String first = firstName(customer);
        String greeting;
        if (customer != null && customer.isFriendsAndFamily()) {
            String who = first != null ? first : "there";
            greeting = "Hi " + who + "! \uD83D\uDC9B You're one of our Tranch\u00e9 family & friends — "
                    + "you get special flat pricing, and you can order any item on any delivery day.\n\n";
        } else if (first != null) {
            greeting = "Hi " + first + "! \uD83D\uDC4B Welcome back to Tranch\u00e9 Bakery.\n\n";
        } else {
            greeting = "Welcome to Tranch\u00e9 Bakery. \uD83E\uDD56\n\n";
        }
        // Nudge: surface any account credit so the customer knows it'll come off their next order.
        String creditNote = "";
        if (customer != null && customer.getCreditBalance() != null
                && customer.getCreditBalance().signum() > 0) {
            creditNote = "\uD83D\uDCB3 You have \u20B9" + customer.getCreditBalance().stripTrailingZeros().toPlainString()
                    + " in credit — it'll come off your next order.\n\n";
        }
        return body.replace("{greeting}", greeting + creditNote);
    }

    private String firstName(Customer customer) {
        if (customer == null || customer.getName() == null) return null;
        String n = customer.getName().trim();
        if (n.isEmpty() || n.equalsIgnoreCase("unknown")) return null;
        return n.split("\\s+")[0];
    }

    private TransitionConfig findTransition(StateConfig state, String input, String messageType) {
        if (state.getTransitions() == null) return null;

        for (TransitionConfig t : state.getTransitions()) {
            if (t.getMatchType() != null) {
                if (t.getMatchType().equalsIgnoreCase(messageType)) return t;
                continue;
            }
            if ("*".equals(t.getMatch())) return t;
            String candidate = t.isIgnoreCase() ? input.trim().toLowerCase() : input.trim();
            String pattern   = t.isIgnoreCase() ? t.getMatch().toLowerCase() : t.getMatch();
            if (candidate.equals(pattern)) return t;
        }
        return null;
    }

    private void executeAction(String actionName, ActionContext ctx) {
        actions.stream()
                .filter(a -> a.getName().equals(actionName))
                .findFirst()
                .ifPresentOrElse(
                        a -> {
                            try {
                                a.execute(ctx);
                            } catch (CapacityReservationException | PessimisticLockingFailureException e) {
                                // Abort the complete flow; the outer boundary replies after rollback.
                                throw e;
                            } catch (Exception e) {
                                log.error("Action '{}' threw an exception: {}", actionName, e.getMessage(), e);
                            }
                        },
                        () -> log.warn("No action registered for: {}", actionName));
    }

    private ActionContext buildActionContext(Customer customer, WhatsappConversation conversation,
                                             String input, String messageType, JsonNode rawMessage,
                                             List<Runnable> postCommit) {
        return ActionContext.builder()
                .customer(customer)
                .conversation(conversation)
                .input(input)
                .messageType(messageType)
                .rawMessage(rawMessage)
                .postCommit(postCommit::add)
                .build();
    }
}
