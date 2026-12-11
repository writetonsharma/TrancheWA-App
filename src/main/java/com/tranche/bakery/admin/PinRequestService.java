package com.tranche.bakery.admin;

import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tranche.bakery.conversation.ConversationRepository;
import com.tranche.bakery.conversation.WhatsappConversation;
import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.flow.FlowLoader;
import com.tranche.bakery.flow.MessageConfig;
import com.tranche.bakery.whatsapp.CustomerNotifier;
import com.tranche.bakery.whatsapp.SendOutcome;
import com.tranche.bakery.whatsapp.WhatsAppMessage;

import lombok.RequiredArgsConstructor;

/** Admin asks a customer for their delivery pin; their next shared location is saved by the PIN_UPDATE flow. */
@Service
@RequiredArgsConstructor
public class PinRequestService {

    static final String PIN_STATE = "PIN_UPDATE";
    // An order payment still being settled in chat must not be pushed out of its state.
    private static final Set<String> BUSY_STATES = Set.of(
            "PAYMENT_PENDING", "PAYMENT_RECEIVED", "SUB_PAYMENT", "LATE_PAYMENT_DATE", "PAYMENT_ORDER_SELECT");

    public enum Result { SENT, NOT_SENT, BUSY, NO_PHONE }

    private final ConversationRepository conversations;
    private final FlowLoader flowLoader;
    private final CustomerNotifier customerNotifier;

    @Transactional
    public Result request(Customer customer) {
        if (customer.getPhone() == null || customer.getPhone().isBlank()) return Result.NO_PHONE;
        WhatsappConversation conversation = conversations.findTopByCustomerOrderByStartedAtDesc(customer)
                .orElseGet(() -> {
                    WhatsappConversation created = new WhatsappConversation();
                    created.setCustomer(customer);
                    return created;
                });
        if (BUSY_STATES.contains(conversation.getState())) return Result.BUSY;

        MessageConfig prompt = flowLoader.getState(PIN_STATE).getEntryMessage();
        List<WhatsAppMessage.Button> buttons = prompt.getButtons().stream()
                .map(b -> new WhatsAppMessage.Button(b.getId(), b.getTitle())).toList();
        SendOutcome outcome = customerNotifier.pinRequest(customer, prompt.getBody(), buttons);
        if (outcome != SendOutcome.SENT) return Result.NOT_SENT;

        conversation.setState(PIN_STATE);
        conversations.save(conversation);
        return Result.SENT;
    }
}
